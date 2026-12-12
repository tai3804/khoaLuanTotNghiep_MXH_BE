package iuh.fit.commonframework.infrastructure.outbox;

import iuh.fit.commonframework.infrastructure.messaging.IdempotentConsumer;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.errors.SerializationException;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Luồng nền đọc bảng outbox và đẩy sự kiện sang Kafka.
 *
 * <p>Mỗi vòng: thuê (claim) một lô dòng PENDING trong một câu lệnh ngắn rồi <b>trả kết nối DB</b> trước khi nói chuyện
 * với Kafka (pool Hikari chỉ có vài kết nối, không được giữ trong lúc Kafka chậm hoặc sập), gửi cả lô, chờ ack
 * ({@code acks=all} + idempotent producer), rồi đánh dấu SENT/lỗi bằng các câu lệnh ngắn.
 *
 * <p>Giao hàng là <b>ít nhất một lần</b>: nếu tiến trình chết giữa lúc Kafka đã nhận và lúc đánh dấu SENT thì dòng
 * được gửi lại sau khi lease hết hạn, nên bên nhận phải chịu được sự kiện lặp.
 *
 * <p>Kafka sập: lần gửi đầu tiên lỗi (metadata timeout) thì cả lô còn lại bị bỏ qua ngay không chờ thêm, mỗi dòng hẹn
 * thử lại theo backoff 2s, 4s ... tối đa 60s. Sự kiện quá {@code deadAfterHours} giờ tuổi thì chuyển DEAD.
 */
@Slf4j
public class OutboxRelay implements SmartLifecycle {

    /** Cấu hình vận hành của relay. */
    public record Settings(int batchSize, long idleMs, long sendTimeoutMs, int deadAfterHours,
                           int keepSentHours, int keepDeadHours) {
    }

    private static final long MAINTENANCE_EVERY_MS = TimeUnit.MINUTES.toMillis(10);

    private final OutboxStore store;
    private final KafkaTemplate<String, byte[]> template;
    private final Runnable onStop;
    private final Settings settings;
    private final Semaphore wake = new Semaphore(0);

    private volatile boolean running;
    private volatile boolean degraded;
    private Thread thread;

    public OutboxRelay(OutboxStore store, KafkaTemplate<String, byte[]> template, Runnable onStop, Settings settings) {
        this.store = store;
        this.template = template;
        this.onStop = onStop;
        this.settings = settings;
    }

    /** Đánh thức relay ngay (gọi sau khi một transaction có ghi outbox vừa commit). */
    public void wakeUp() {
        if (wake.availablePermits() < 1) {
            wake.release();
        }
    }

    @Override
    public synchronized void start() {
        if (running || !store.isAvailable()) {
            return;
        }
        running = true;
        thread = new Thread(this::loop, "outbox-relay-" + store.source());
        thread.setDaemon(true);
        thread.start();
        log.info("Outbox relay started for '{}' (batch={}, idle={}ms)", store.source(),
                settings.batchSize(), settings.idleMs());
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        wake.release();
        try {
            thread.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        onStop.run();
        log.info("Outbox relay stopped for '{}'", store.source());
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop() {
        long nextMaintenance = System.currentTimeMillis() + MAINTENANCE_EVERY_MS;
        while (running) {
            int claimed = 0;
            try {
                claimed = drainOnce();
            } catch (Exception ex) {
                // Thường là DB chập chờn: lần sau thử lại, không để luồng relay chết.
                log.warn("Outbox relay cycle failed: {}", ex.toString());
            }
            if (claimed >= settings.batchSize()) {
                continue; // còn việc, không ngủ
            }
            if (System.currentTimeMillis() >= nextMaintenance) {
                nextMaintenance = System.currentTimeMillis() + MAINTENANCE_EVERY_MS;
                try {
                    int purged = store.purge(settings.keepSentHours(), settings.keepDeadHours());
                    if (purged > 0) {
                        log.info("Outbox purge removed {} old rows", purged);
                    }
                    long dead = store.countDead();
                    if (dead > 0) {
                        log.warn("Outbox has {} DEAD events for '{}' (never delivered, kept {}h for inspection). "
                                        + "Check: SELECT topic, last_error, created_at FROM outbox_event "
                                        + "WHERE source_service = '{}' AND status = 'DEAD'",
                                dead, store.source(), settings.keepDeadHours(), store.source());
                    }
                } catch (Exception ex) {
                    log.warn("Outbox purge failed: {}", ex.toString());
                }
            }
            try {
                wake.tryAcquire(settings.idleMs(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            wake.drainPermits();
        }
    }

    /** Xử lý một lô. Trả về số dòng đã thuê (0 = outbox đang rỗng). */
    int drainOnce() {
        List<OutboxStore.Claimed> batch = store.claim(settings.batchSize());
        if (batch.isEmpty()) {
            return 0;
        }

        record Inflight(OutboxStore.Claimed row, CompletableFuture<SendResult<String, byte[]>> future) {
        }

        List<Inflight> inflight = new ArrayList<>();
        List<UUID> sent = new ArrayList<>();
        int failed = 0;
        String firstError = null;
        Throwable transportFailure = null;

        for (OutboxStore.Claimed row : batch) {
            if (transportFailure != null) {
                fail(row, transportFailure);
                failed++;
                continue;
            }
            try {
                CompletableFuture<SendResult<String, byte[]>> future = template.send(toRecord(row));
                Throwable immediate = failureOf(future);
                if (immediate != null) {
                    throw immediate instanceof Exception e ? e : new IllegalStateException(immediate);
                }
                inflight.add(new Inflight(row, future));
            } catch (Exception ex) {
                if (firstError == null) {
                    firstError = describe(ex);
                }
                if (!isPermanent(ex)) {
                    transportFailure = ex; // Kafka không với tới được: khỏi thử các dòng còn lại trong lô
                }
                fail(row, ex);
                failed++;
            }
        }

        for (Inflight item : inflight) {
            try {
                item.future().get(settings.sendTimeoutMs(), TimeUnit.MILLISECONDS);
                sent.add(item.row().id());
            } catch (ExecutionException | TimeoutException ex) {
                Throwable cause = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
                if (firstError == null) {
                    firstError = describe(cause);
                }
                fail(item.row(), cause);
                failed++;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                fail(item.row(), ex);
                failed++;
            }
        }

        store.markSent(sent);

        if (failed > 0) {
            degraded = true;
            log.warn("Outbox relay: {} of {} events not delivered, will retry (first error: {})",
                    failed, batch.size(), firstError);
        } else if (degraded) {
            degraded = false;
            log.info("Outbox relay recovered: delivered {} events", sent.size());
        } else {
            log.debug("Outbox relay delivered {} events", sent.size());
        }
        return batch.size();
    }

    private ProducerRecord<String, byte[]> toRecord(OutboxStore.Claimed row) {
        RecordHeaders headers = new RecordHeaders();
        row.headers().forEach((name, value) ->
                headers.add(name, value == null ? null : value.getBytes(StandardCharsets.UTF_8)));
        // id dòng outbox không đổi qua mọi lần gửi lại => consumer dùng nó để bỏ qua sự kiện trùng
        headers.add(IdempotentConsumer.EVENT_ID_HEADER, row.id().toString().getBytes(StandardCharsets.UTF_8));
        return new ProducerRecord<>(row.topic(), null, row.key(), row.payload(), headers);
    }

    private void fail(OutboxStore.Claimed row, Throwable ex) {
        try {
            boolean dead = store.markFailed(row.id(), describe(ex), backoffSeconds(row.attempts()), isPermanent(ex),
                    settings.deadAfterHours());
            if (dead) {
                log.error("Outbox event {} (topic '{}') is now DEAD and will NOT be delivered: {} "
                                + "(created {}, attempts {})",
                        row.id(), row.topic(), describe(ex), row.createdAt(), row.attempts() + 1);
            }
        } catch (Exception dbEx) {
            // Không ghi được trạng thái lỗi: lease sẽ hết hạn và dòng tự được thử lại.
            log.warn("Outbox could not record failure for {}: {}", row.id(), dbEx.toString());
        }
    }

    static int backoffSeconds(int attempts) {
        return (int) Math.min(60L, 1L << Math.min(Math.max(attempts, 1), 6));
    }

    /** Lỗi do chính bản tin (quá lớn, sai topic, không serialize được): thử lại cũng vô ích. */
    static boolean isPermanent(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof RecordTooLargeException || t instanceof InvalidTopicException
                    || t instanceof SerializationException || t instanceof IllegalArgumentException) {
                return true;
            }
        }
        return false;
    }

    private static Throwable failureOf(CompletableFuture<?> future) {
        if (!future.isCompletedExceptionally()) {
            return null;
        }
        try {
            future.join();
            return null;
        } catch (CompletionException | java.util.concurrent.CancellationException ex) {
            return ex.getCause() != null ? ex.getCause() : ex;
        }
    }

    private static String describe(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}
