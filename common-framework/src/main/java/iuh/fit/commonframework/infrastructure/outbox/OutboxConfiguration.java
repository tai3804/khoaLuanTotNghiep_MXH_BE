package iuh.fit.commonframework.infrastructure.outbox;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.ProducerListener;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

/**
 * Bật transactional outbox cho mọi service dùng common-framework.
 *
 * <p>Bean {@code kafkaTemplate} khai báo ở đây khiến Spring Boot không tạo template mặc định nữa (cấu hình của người
 * dùng luôn đi trước auto-configuration), nên chỗ nào đang tiêm {@code KafkaTemplate<String, Object>} đều nhận
 * {@link OutboxKafkaTemplate}. Tắt bằng {@code app.outbox.enabled=false} để quay về gửi thẳng.
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "app.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OutboxConfiguration {

    @Bean(initMethod = "initSchema")
    public OutboxStore outboxStore(DataSource dataSource, Environment env) {
        String source = env.getProperty("spring.application.name", "unknown-service");
        int lease = env.getProperty("app.outbox.lease-seconds", Integer.class, 60);
        return new OutboxStore(dataSource, source, lease);
    }

    @Bean
    public OutboxRelay outboxRelay(OutboxStore store, ProducerFactory<?, ?> producerFactory, Environment env) {
        // Producer riêng cho relay: gửi byte đã serialize sẵn, chờ ack đầy đủ, và KHÔNG chặn lâu khi Kafka sập
        // (max.block.ms ngắn) để một lần Kafka chết không giữ luồng relay hàng phút.
        Map<String, Object> config = new HashMap<>(producerFactory.getConfigurationProperties());
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 3_000);
        config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5_000);
        config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 15_000);
        config.put(ProducerConfig.LINGER_MS_CONFIG, 5);
        config.remove(ProducerConfig.TRANSACTIONAL_ID_CONFIG);

        DefaultKafkaProducerFactory<String, byte[]> relayFactory = new DefaultKafkaProducerFactory<>(config);
        KafkaTemplate<String, byte[]> relayTemplate = new KafkaTemplate<>(relayFactory);
        // Lỗi gửi đã được relay ghi lại (một dòng log mỗi lô); tắt listener mặc định để khỏi in lặp từng bản tin.
        relayTemplate.setProducerListener(new ProducerListener<>() {
        });

        OutboxRelay.Settings settings = new OutboxRelay.Settings(
                env.getProperty("app.outbox.batch-size", Integer.class, 50),
                env.getProperty("app.outbox.poll-interval-ms", Long.class, 5_000L),
                env.getProperty("app.outbox.send-timeout-ms", Long.class, 20_000L),
                env.getProperty("app.outbox.dead-after-hours", Integer.class, 24),
                env.getProperty("app.outbox.keep-sent-hours", Integer.class, 24),
                env.getProperty("app.outbox.keep-dead-hours", Integer.class, 168));
        return new OutboxRelay(store, relayTemplate, relayFactory::destroy, settings);
    }

    @Bean
    @SuppressWarnings("unchecked")
    public OutboxKafkaTemplate kafkaTemplate(ProducerFactory<?, ?> producerFactory, OutboxStore store,
                                             OutboxRelay relay, Environment env) {
        int maxPayload = env.getProperty("app.outbox.max-payload-bytes", Integer.class, 256 * 1024);
        return new OutboxKafkaTemplate((ProducerFactory<String, Object>) producerFactory, store, relay,
                instantiateValueSerializer(producerFactory.getConfigurationProperties()), maxPayload);
    }

    /**
     * Tạo đúng loại serializer mà producer đang dùng ({@code spring.kafka.producer.value-serializer}, thường là
     * {@code JsonSerializer}) để byte lưu trong outbox giống hệt byte producer sẽ gửi. Trả {@code null} nếu không tạo
     * được: template sẽ gửi thẳng như cũ.
     */
    @SuppressWarnings("unchecked")
    static Serializer<Object> instantiateValueSerializer(Map<String, Object> producerConfig) {
        Object configured = producerConfig.get(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG);
        try {
            Class<?> type = configured instanceof Class<?> c ? c
                    : configured == null ? null : Class.forName(configured.toString());
            if (type == null || !Serializer.class.isAssignableFrom(type)) {
                return null;
            }
            Serializer<Object> serializer = (Serializer<Object>) type.getDeclaredConstructor().newInstance();
            serializer.configure(producerConfig, false);
            return serializer;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            log.warn("Outbox: cannot create value serializer '{}' ({}); events will be sent directly",
                    configured, ex.toString());
            return null;
        }
    }
}
