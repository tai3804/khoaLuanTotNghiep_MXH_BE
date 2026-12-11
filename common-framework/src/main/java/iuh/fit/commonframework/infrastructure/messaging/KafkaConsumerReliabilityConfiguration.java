package iuh.fit.commonframework.infrastructure.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;

/**
 * Độ tin cậy phía consumer cho mọi service dùng common-framework (cặp với outbox phía producer):
 * <ul>
 *   <li>{@link IdempotentConsumer}: chống xử lý trùng sự kiện giao lại;</li>
 *   <li>error handler dùng chung: thử lại có backoff rồi chuyển vào {@code <topic>.DLT}.</li>
 * </ul>
 * Tắt từng phần bằng {@code app.kafka.consumer.dedupe-enabled=false} / {@code app.kafka.consumer.dlt-enabled=false}.
 */
@Slf4j
@Configuration
public class KafkaConsumerReliabilityConfiguration {

    @Bean(initMethod = "initSchema")
    public ProcessedEventStore processedEventStore(DataSource dataSource, Environment env) {
        return new ProcessedEventStore(dataSource, env.getProperty("app.kafka.consumer.dedupe-keep-days", Integer.class, 7));
    }

    @Bean
    public IdempotentConsumer idempotentConsumer(ProcessedEventStore store,
                                                 ObjectProvider<PlatformTransactionManager> transactionManager,
                                                 Environment env) {
        boolean enabled = env.getProperty("app.kafka.consumer.dedupe-enabled", Boolean.class, true);
        PlatformTransactionManager tm = transactionManager.getIfUnique();
        if (enabled && tm == null) {
            log.warn("Consumer de-duplication disabled: no unique PlatformTransactionManager");
        }
        return new IdempotentConsumer(store, tm == null ? null : new TransactionTemplate(tm), enabled);
    }

    /**
     * Spring Boot tự gắn bean {@code CommonErrorHandler} vào container factory mặc định của mọi {@code @KafkaListener}.
     */
    @Bean
    @ConditionalOnProperty(prefix = "app.kafka.consumer", name = "dlt-enabled", havingValue = "true", matchIfMissing = true)
    public DefaultErrorHandler kafkaConsumerErrorHandler(ProducerFactory<?, ?> producerFactory, Environment env) {
        int maxRetries = env.getProperty("app.kafka.consumer.max-retries", Integer.class, 4);
        long initial = env.getProperty("app.kafka.consumer.retry-initial-interval-ms", Long.class, 1_000L);
        long max = env.getProperty("app.kafka.consumer.retry-max-interval-ms", Long.class, 10_000L);
        return ConsumerErrorHandling.createErrorHandler(producerFactory.getConfigurationProperties(), maxRetries, initial, max);
    }
}
