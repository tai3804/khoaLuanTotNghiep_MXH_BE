package iuh.fit.commonframework.infrastructure.messaging;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Dựng error handler cho mọi Kafka listener: thử lại có backoff, hết lượt thì đưa bản tin vào topic
 * {@code <topic>.DLT} để còn điều tra và phát lại, thay vì mất hẳn như khi listener tự nuốt lỗi.
 *
 * <ul>
 *   <li>Lỗi tạm thời (DB chập chờn, SMTP lỗi...): thử lại {@code maxRetries} lần, cách nhau 1s, 2s, 4s... tối đa
 *       {@code maxIntervalMs}. Việc thử lại chạy ngay trên luồng consumer nên tổng thời gian chặn phải nhỏ hơn rất nhiều
 *       {@code max.poll.interval.ms} (5 phút); mặc định tối đa khoảng 15 giây mỗi bản tin.</li>
 *   <li>Lỗi vĩnh viễn (không giải mã được bản tin, dữ liệu sai kiểu, {@link IllegalArgumentException}): vào DLT ngay.</li>
 *   <li>Không gửi được vào DLT (Kafka chặn tạo topic...): ghi log ERROR kèm vị trí bản tin rồi bỏ qua để không làm kẹt
 *       cả partition mãi mãi. Đây cũng là hành vi trước đây của Spring (log rồi bỏ).</li>
 * </ul>
 */
@Slf4j
public final class ConsumerErrorHandling {

    public static final String DLT_SUFFIX = ".DLT";

    private ConsumerErrorHandling() {
    }

    public static DefaultErrorHandler createErrorHandler(Map<String, Object> producerConfig, int maxRetries,
                                                         long initialIntervalMs, long maxIntervalMs) {
        Map<String, Object> base = new HashMap<>(producerConfig);
        base.remove(ProducerConfig.TRANSACTIONAL_ID_CONFIG);
        base.put(ProducerConfig.ACKS_CONFIG, "all");
        base.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000);
        base.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5_000);
        base.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 15_000);
        base.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);

        // Bản tin đã giải mã được: gửi lại bằng đúng serializer của service (thường là JsonSerializer).
        KafkaTemplate<Object, Object> objectTemplate = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(base));

        // Bản tin không giải mã được: recoverer lấy lại byte gốc từ header của ErrorHandlingDeserializer.
        Map<String, Object> rawConfig = new HashMap<>(base);
        rawConfig.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        KafkaTemplate<Object, Object> rawTemplate = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(rawConfig));

        Map<Class<?>, KafkaOperations<? extends Object, ? extends Object>> templates = new LinkedHashMap<>();
        templates.put(byte[].class, rawTemplate);
        templates.put(Object.class, objectTemplate);
        return withDeadLetter(templates, maxRetries, initialIntervalMs, maxIntervalMs);
    }

    static DefaultErrorHandler withDeadLetter(Map<Class<?>, KafkaOperations<? extends Object, ? extends Object>> templates,
                                              int maxRetries, long initialIntervalMs, long maxIntervalMs) {
        DeadLetterPublishingRecoverer dlt = new DeadLetterPublishingRecoverer(templates,
                // partition -1: để producer tự chọn, không đòi DLT có đủ số partition như topic gốc
                (record, ex) -> new TopicPartition(record.topic() + DLT_SUFFIX, -1));
        dlt.setFailIfSendResultIsError(true);
        dlt.setWaitForSendResultTimeout(Duration.ofSeconds(10));

        return handlerWith(safeRecoverer(dlt::accept), maxRetries, initialIntervalMs, maxIntervalMs);
    }

    /** Gửi vào DLT; nếu chính việc đó thất bại thì ghi log ERROR rồi bỏ qua (không ném lỗi, để không kẹt partition). */
    static ConsumerRecordRecoverer safeRecoverer(BiConsumer<ConsumerRecord<?, ?>, Exception> publishToDlt) {
        return (record, ex) -> {
            try {
                publishToDlt.accept(record, ex);
                log.error("Kafka record moved to {}{}: partition={} offset={} key={} cause={}",
                        record.topic(), DLT_SUFFIX, record.partition(), record.offset(), record.key(), rootMessage(ex));
            } catch (RuntimeException sendFailure) {
                log.error("Kafka record DROPPED because it could not be published to {}{}: partition={} offset={} key={} "
                                + "cause={} dltError={}",
                        record.topic(), DLT_SUFFIX, record.partition(), record.offset(), record.key(), rootMessage(ex),
                        rootMessage(sendFailure));
            }
        };
    }

    static DefaultErrorHandler handlerWith(ConsumerRecordRecoverer recoverer, int maxRetries,
                                           long initialIntervalMs, long maxIntervalMs) {
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(Math.max(0, maxRetries));
        backOff.setInitialInterval(Math.max(1, initialIntervalMs));
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(Math.max(initialIntervalMs, maxIntervalMs));

        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        // Dữ liệu sai (UUID.fromString, Enum.valueOf...) thì thử lại bao nhiêu lần cũng vẫn sai.
        handler.addNotRetryableExceptions(IllegalArgumentException.class);
        return handler;
    }

    private static String rootMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}
