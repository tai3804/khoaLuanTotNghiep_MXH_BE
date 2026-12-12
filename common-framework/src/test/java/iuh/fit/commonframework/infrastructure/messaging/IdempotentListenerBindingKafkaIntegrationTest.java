package iuh.fit.commonframework.infrastructure.messaging;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Chạy với Kafka thật (tự bỏ qua nếu không có). Kiểm tra đúng chỗ mà unit test và test container thường không với tới:
 * cách Spring Kafka <b>gán tham số header cho một {@code @KafkaListener}</b> và việc dedupe chạy trọn vẹn qua nó.
 *
 * <p>Lỗi thật đã gặp khi chạy E2E: khai báo tham số header kiểu {@code Object} khiến Spring gán nhầm cả
 * {@code ConsumerRecord} (đối tượng "provided" khớp kiểu {@code Object}) thay vì giá trị header, nên mọi sự kiện có cùng
 * một "id" và sự kiện thứ hai trở đi đều bị coi là trùng và mất.
 */
class IdempotentListenerBindingKafkaIntegrationTest {

    private static final String BOOTSTRAP = System.getProperty("kafka.it.bootstrap", "localhost:9092");
    private static final String TOPIC = "it.binding." + UUID.randomUUID().toString().substring(0, 8);

    private static final List<String> RUN_LOG = new CopyOnWriteArrayList<>();
    private static final List<Object> OBJECT_TYPED_PARAM = new CopyOnWriteArrayList<>();
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();

    private static AdminClient admin;

    @BeforeAll
    static void connect() throws Exception {
        Map<String, Object> cfg = new HashMap<>();
        cfg.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        cfg.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 4000);
        cfg.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 4000);
        try {
            admin = AdminClient.create(cfg);
            admin.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1))).all().get(8, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ex) {
            if (admin != null) {
                admin.close(Duration.ofSeconds(1));
                admin = null;
            }
            assumeTrue(false, "Kafka không dùng được cho integration test: " + ex);
        }
    }

    @AfterAll
    static void cleanUp() {
        if (admin != null) {
            admin.deleteTopics(List.of(TOPIC));
            admin.close(Duration.ofSeconds(2));
        }
    }

    /** Listener y hệt cách các service thật khai báo. */
    static class Listeners {
        private final IdempotentConsumer idempotentConsumer;

        Listeners(IdempotentConsumer idempotentConsumer) {
            this.idempotentConsumer = idempotentConsumer;
        }

        @KafkaListener(topics = "#{@itTopic}", groupId = "it-binding-typed")
        public void typed(Map<String, Object> event,
                          @Header(name = IdempotentConsumer.EVENT_ID_HEADER, required = false) byte[] eventId) {
            idempotentConsumer.runOnce("it-listener", eventId, () -> RUN_LOG.add(String.valueOf(event.get("n"))));
        }

        /** Chỉ để ghi lại điều Spring thật sự gán cho tham số {@code Object} (xem javadoc lớp). */
        @KafkaListener(topics = "#{@itTopic}", groupId = "it-binding-object")
        public void objectTyped(Map<String, Object> event,
                                @Header(name = IdempotentConsumer.EVENT_ID_HEADER, required = false) Object eventId) {
            OBJECT_TYPED_PARAM.add(eventId);
        }
    }

    @Configuration
    @EnableKafka
    static class Config {
        @Bean
        String itTopic() {
            return TOPIC;
        }

        @Bean
        ProcessedEventStore store() {
            ProcessedEventStore store = mock(ProcessedEventStore.class);
            when(store.isAvailable()).thenReturn(true);
            when(store.markProcessed(any(), any())).thenAnswer(inv -> SEEN.add(inv.getArgument(0) + "/" + inv.getArgument(1)));
            return store;
        }

        @Bean
        IdempotentConsumer idempotentConsumer(ProcessedEventStore store) {
            return new IdempotentConsumer(store, new TransactionTemplate(mock(PlatformTransactionManager.class,
                    inv -> inv.getMethod().getName().equals("getTransaction")
                            ? mock(org.springframework.transaction.TransactionStatus.class) : null)), true);
        }

        @Bean
        Listeners listeners(IdempotentConsumer idempotentConsumer) {
            return new Listeners(idempotentConsumer);
        }

        @Bean
        ConcurrentKafkaListenerContainerFactory<String, Object> kafkaListenerContainerFactory() {
            Map<String, Object> cfg = new HashMap<>();
            cfg.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
            cfg.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            cfg.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            cfg.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, JsonDeserializer.class);
            cfg.put(JsonDeserializer.VALUE_DEFAULT_TYPE, "java.util.HashMap");
            cfg.put(JsonDeserializer.TRUSTED_PACKAGES, "*");
            cfg.put(JsonDeserializer.USE_TYPE_INFO_HEADERS, false);
            ConcurrentKafkaListenerContainerFactory<String, Object> factory = new ConcurrentKafkaListenerContainerFactory<>();
            factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(cfg));
            return factory;
        }
    }

    private static void send(KafkaTemplate<String, Object> template, String id, int n) throws Exception {
        ProducerRecord<String, Object> record = new ProducerRecord<>(TOPIC, null, "k", Map.of("n", n));
        if (id != null) {
            record.headers().add(IdempotentConsumer.EVENT_ID_HEADER, id.getBytes(StandardCharsets.UTF_8));
        }
        template.send(record).get();
    }

    @Test
    void headerIsBoundPerMessage_soOnlyRealDuplicatesAreSkipped() throws Exception {
        Map<String, Object> producerCfg = new HashMap<>();
        producerCfg.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        producerCfg.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        producerCfg.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        KafkaTemplate<String, Object> template = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(producerCfg));

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(Config.class)) {
            // đợi consumer sẵn sàng rồi mới gửi để không phụ thuộc thời điểm gán partition
            Thread.sleep(3000);

            send(template, "evt-A", 1);
            send(template, "evt-B", 2);   // id khác => PHẢI được xử lý (đây là điều lỗi Object làm hỏng)
            send(template, "evt-A", 3);   // giao lại evt-A => bị bỏ qua
            send(template, null, 4);      // không có header => luôn xử lý
            send(template, null, 5);      // không có header => luôn xử lý

            await().atMost(Duration.ofSeconds(30)).until(() -> OBJECT_TYPED_PARAM.size() == 5 && RUN_LOG.size() >= 4);
            Thread.sleep(1000);

            assertThat(RUN_LOG).containsExactlyInAnyOrder("1", "2", "4", "5");
            assertThat(SEEN).containsExactlyInAnyOrder("it-listener/evt-A", "it-listener/evt-B");

            // Ghi nhận cái bẫy: tham số Object nhận ConsumerRecord, KHÔNG phải header.
            assertThat(OBJECT_TYPED_PARAM).allSatisfy(value -> assertThat(value).isInstanceOf(ConsumerRecord.class));
        } finally {
            template.destroy();
        }
    }
}
