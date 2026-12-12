package iuh.fit.commonframework.infrastructure.outbox;

import io.micrometer.observation.Observation;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.Serializer;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * {@link KafkaTemplate} thay thế bean mặc định của Spring Boot: mọi lệnh {@code kafkaTemplate.send(...)} có sẵn trong
 * code <b>không gọi Kafka ngay</b> mà ghi một dòng vào bảng {@code outbox_event} trong cùng transaction DB với nghiệp
 * vụ. {@link OutboxRelay} sẽ đẩy dòng đó sang Kafka sau khi commit.
 *
 * <p>Nhờ vậy: (1) Kafka sập không làm mất sự kiện và không làm request bị treo chờ broker; (2) nghiệp vụ rollback thì sự
 * kiện cũng không được phát; (3) không phải sửa từng chỗ gọi {@code send}.
 *
 * <p>Future trả về hoàn tất ngay khi sự kiện đã nằm trong outbox, <b>không</b> phản ánh việc broker đã nhận. Các trường
 * hợp vẫn gửi thẳng như trước (cách cũ, không có bảo đảm outbox):
 * <ul>
 *   <li>bản tin lớn hơn {@code app.outbox.max-payload-bytes} (vd. {@code post.created} mang theo byte file);</li>
 *   <li>không serialize được theo cấu hình producer, key không phải String, hoặc bảng outbox không dùng được;</li>
 *   <li>trong {@link #sendDirectly(Supplier)}.</li>
 * </ul>
 */
@Slf4j
public class OutboxKafkaTemplate extends KafkaTemplate<String, Object> {

    private static final ThreadLocal<Boolean> DIRECT = new ThreadLocal<>();

    private final OutboxStore store;
    private final OutboxRelay relay;
    private final Serializer<Object> valueSerializer;
    private final int maxPayloadBytes;

    public OutboxKafkaTemplate(ProducerFactory<String, Object> producerFactory, OutboxStore store, OutboxRelay relay,
                               Serializer<Object> valueSerializer, int maxPayloadBytes) {
        super(producerFactory);
        this.store = store;
        this.relay = relay;
        this.valueSerializer = valueSerializer;
        this.maxPayloadBytes = maxPayloadBytes;
    }

    /**
     * Chạy {@code action} (thường là một lệnh {@code send}) và ép gửi thẳng Kafka, bỏ qua outbox. Dùng khi người gọi cần
     * kết quả gửi thật để xử lý lỗi ngay (vd. đăng bài kèm file: lỗi gửi thì đánh dấu upload thất bại).
     */
    public static <T> T sendDirectly(Supplier<T> action) {
        Boolean previous = DIRECT.get();
        DIRECT.set(Boolean.TRUE);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                DIRECT.remove();
            } else {
                DIRECT.set(previous);
            }
        }
    }

    @Override
    protected CompletableFuture<SendResult<String, Object>> doSend(ProducerRecord<String, Object> record,
                                                                   Observation observation) {
        if (Boolean.TRUE.equals(DIRECT.get()) || valueSerializer == null || !store.isAvailable()) {
            return super.doSend(record, observation);
        }

        Prepared prepared;
        try {
            prepared = prepare(record);
        } catch (RuntimeException ex) {
            log.warn("Outbox could not serialize event for topic '{}' ({}); sending directly",
                    record.topic(), ex.toString());
            return super.doSend(record, observation);
        }
        if (prepared == null) {
            return super.doSend(record, observation);
        }

        boolean inTransaction = TransactionSynchronizationManager.isActualTransactionActive();
        try {
            store.insert(record.topic(), prepared.key(), prepared.payload(), prepared.headers());
        } catch (RuntimeException ex) {
            if (inTransaction) {
                // Giao dịch DB đã hỏng/đang hỏng: để nó rollback cùng nghiệp vụ, đừng phát sự kiện "ma".
                throw ex;
            }
            log.warn("Outbox insert failed for topic '{}' ({}); sending directly", record.topic(), ex.toString());
            return super.doSend(record, observation);
        }

        wakeRelay(inTransaction);
        if (observation != null) {
            observation.stop();
        }
        return CompletableFuture.completedFuture(new SendResult<>(record, null));
    }

    private record Prepared(String key, byte[] payload, Map<String, String> headers) {
    }

    /** Trả {@code null} nếu bản tin không nên đi qua outbox (lớn quá, key lạ, giá trị null). */
    private Prepared prepare(ProducerRecord<String, Object> record) {
        if (record.value() == null || record.partition() != null) {
            return null;
        }
        // Serialize đúng như producer sẽ làm (cùng class serializer + cùng cấu hình spring.json.*), kể cả header kiểu
        // __TypeId__ mà bên nhận dựa vào để giải mã.
        RecordHeaders headers = new RecordHeaders(record.headers().toArray());
        byte[] payload = valueSerializer.serialize(record.topic(), headers, record.value());
        if (payload == null) {
            return null;
        }
        if (payload.length > maxPayloadBytes) {
            log.debug("Event for topic '{}' is {} bytes (> {}): not stored in outbox, sending directly",
                    record.topic(), payload.length, maxPayloadBytes);
            return null;
        }
        Map<String, String> headerMap = new LinkedHashMap<>();
        for (Header header : headers) {
            headerMap.put(header.key(), header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8));
        }
        return new Prepared(record.key(), payload, headerMap);
    }

    private void wakeRelay(boolean inTransaction) {
        if (relay == null) {
            return;
        }
        if (inTransaction && TransactionSynchronizationManager.isSynchronizationActive()) {
            // Chỉ đánh thức sau khi commit: lúc đó dòng outbox mới nhìn thấy được từ kết nối của relay.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    relay.wakeUp();
                }
            });
        } else {
            relay.wakeUp();
        }
    }
}
