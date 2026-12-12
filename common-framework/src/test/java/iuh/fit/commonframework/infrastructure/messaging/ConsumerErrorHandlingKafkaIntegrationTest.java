package iuh.fit.commonframework.infrastructure.messaging;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.support.serializer.JsonSerializer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Chạy với Kafka thật (mặc định localhost:9092, ghi đè bằng -Dkafka.it.bootstrap), tự bỏ qua nếu không kết nối được.
 * Dùng topic ngẫu nhiên và xoá khi xong. Kiểm chứng error handler dùng chung của mọi service:
 * thử lại đủ số lần rồi vào {@code <topic>.DLT}, lỗi dữ liệu vào DLT ngay không thử lại, bản tin hỏng không giải mã
 * được vào DLT với đúng byte gốc, và bản tin tốt phía sau không bị kẹt.
 */
class ConsumerErrorHandlingKafkaIntegrationTest {

    private static final String BOOTSTRAP = System.getProperty("kafka.it.bootstrap", "localhost:9092");
    private static final int MAX_RETRIES = 2;

    private static AdminClient admin;

    private String topic;
    private String dltTopic;
    private final List<String> handled = new CopyOnWriteArrayList<>();
    private KafkaMessageListenerContainer<String, Object> container;
    private KafkaTemplate<String, Object> producer;
    private KafkaTemplate<String, byte[]> rawProducer;

    @BeforeAll
    static void connect() {
        Map<String, Object> cfg = new HashMap<>();
        cfg.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        cfg.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 4000);
        cfg.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 4000);
        try {
            admin = AdminClient.create(cfg);
            admin.listTopics().names().get(4, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ex) {
            if (admin != null) {
                admin.close(Duration.ofSeconds(1));
                admin = null;
            }
            assumeTrue(false, "Kafka không dùng được cho integration test: " + ex);
        }
    }

    @AfterAll
    static void close() {
        if (admin != null) {
            admin.close(Duration.ofSeconds(2));
        }
    }

    private Map<String, Object> producerConfig() {
        Map<String, Object> cfg = new HashMap<>();
        cfg.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        cfg.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        cfg.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        return cfg;
    }

    @BeforeEach
    void start() throws Exception {
        String id = UUID.randomUUID().toString().substring(0, 8);
        topic = "it.errhandler." + id;
        dltTopic = topic + ConsumerErrorHandling.DLT_SUFFIX;
        admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1), new NewTopic(dltTopic, 1, (short) 1)))
                .all().get(10, java.util.concurrent.TimeUnit.SECONDS);

        producer = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(producerConfig()));
        Map<String, Object> rawCfg = new HashMap<>(producerConfig());
        rawCfg.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        rawProducer = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(rawCfg));

        Map<String, Object> consumerCfg = new HashMap<>();
        consumerCfg.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        consumerCfg.put(ConsumerConfig.GROUP_ID_CONFIG, "it-group-" + id);
        consumerCfg.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerCfg.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        // Giống cấu hình của các service: ErrorHandlingDeserializer bọc JsonDeserializer
        consumerCfg.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class);
        consumerCfg.put(ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS, JsonDeserializer.class);
        consumerCfg.put(JsonDeserializer.VALUE_DEFAULT_TYPE, "java.util.LinkedHashMap");
        consumerCfg.put(JsonDeserializer.TRUSTED_PACKAGES, "*");
        consumerCfg.put(JsonDeserializer.USE_TYPE_INFO_HEADERS, false);

        ContainerProperties props = new ContainerProperties(topic);
        props.setMessageListener((MessageListener<String, Object>) record -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> body = (Map<String, Object>) record.value();
            String label = String.valueOf(body.get("label"));
            handled.add(label);
            String mode = String.valueOf(body.get("mode"));
            if ("transient".equals(mode)) {
                throw new IllegalStateException("db down");
            }
            if ("bad-data".equals(mode)) {
                throw new IllegalArgumentException("not a uuid");
            }
        });
        container = new KafkaMessageListenerContainer<>(new DefaultKafkaConsumerFactory<>(consumerCfg), props);
        container.setCommonErrorHandler(ConsumerErrorHandling.createErrorHandler(producerConfig(), MAX_RETRIES, 50, 200));
        container.start();
    }

    @AfterEach
    void stop() throws Exception {
        if (container != null) {
            container.stop();
        }
        if (producer != null) {
            producer.destroy();
        }
        if (rawProducer != null) {
            rawProducer.destroy();
        }
        if (admin != null) {
            admin.deleteTopics(List.of(topic, dltTopic));
        }
    }

    private List<ConsumerRecord<String, byte[]>> readDlt(int expected) {
        Map<String, Object> cfg = new HashMap<>();
        cfg.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        cfg.put(ConsumerConfig.GROUP_ID_CONFIG, "it-dlt-reader-" + UUID.randomUUID());
        cfg.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        cfg.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        cfg.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        List<ConsumerRecord<String, byte[]>> out = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> reader = new KafkaConsumer<>(cfg)) {
            reader.subscribe(Collections.singletonList(dltTopic));
            await().atMost(Duration.ofSeconds(30)).until(() -> {
                reader.poll(Duration.ofMillis(300)).forEach(out::add);
                return out.size() >= expected;
            });
        }
        return out;
    }

    private static String header(ConsumerRecord<String, byte[]> record, String name) {
        var h = record.headers().lastHeader(name);
        return h == null ? null : new String(h.value());
    }

    private long count(String label) {
        return handled.stream().filter(label::equals).count();
    }

    @Test
    void transientFailure_isRetriedThenMovedToDlt_andLaterMessagesAreNotBlocked() throws Exception {
        producer.send(topic, "k1", Map.of("label", "flaky", "mode", "transient")).get();
        producer.send(topic, "k2", Map.of("label", "good", "mode", "ok")).get();

        List<ConsumerRecord<String, byte[]>> dlt = readDlt(1);

        // 1 lần đầu + MAX_RETRIES lần thử lại
        assertThat(count("flaky")).isEqualTo(1 + MAX_RETRIES);
        assertThat(new String(dlt.get(0).value())).contains("\"label\":\"flaky\"");
        assertThat(header(dlt.get(0), "kafka_dlt-original-topic")).isEqualTo(topic);
        assertThat(header(dlt.get(0), "kafka_dlt-exception-message")).contains("db down");
        // bản tin tốt phía sau vẫn được xử lý, partition không bị kẹt
        await().atMost(Duration.ofSeconds(15)).until(() -> count("good") == 1);
    }

    @Test
    void dataError_goesStraightToDltWithoutRetries() throws Exception {
        producer.send(topic, "k1", Map.of("label", "bad", "mode", "bad-data")).get();

        List<ConsumerRecord<String, byte[]>> dlt = readDlt(1);

        assertThat(count("bad")).isEqualTo(1); // IllegalArgumentException: thử lại vô ích nên không thử
        assertThat(header(dlt.get(0), "kafka_dlt-exception-message")).contains("not a uuid");
    }

    @Test
    void undecodablePayload_isPreservedByteForByteInDlt_andListenerIsNeverCalled() throws Exception {
        byte[] garbage = "{this is not json".getBytes();
        rawProducer.send(topic, "k1", garbage).get();
        producer.send(topic, "k2", Map.of("label", "after-garbage", "mode", "ok")).get();

        List<ConsumerRecord<String, byte[]>> dlt = readDlt(1);

        assertThat(dlt.get(0).value()).isEqualTo(garbage);
        await().atMost(Duration.ofSeconds(15)).until(() -> count("after-garbage") == 1);
        assertThat(handled).containsExactly("after-garbage");
    }

    @Test
    void successfulMessages_areNotSentToDlt() throws Exception {
        producer.send(topic, "k1", Map.of("label", "fine", "mode", "ok")).get();

        await().atMost(Duration.ofSeconds(15)).until(() -> count("fine") == 1);
        Thread.sleep(1500);

        assertThat(count("fine")).isEqualTo(1);
        // DLT phải rỗng
        Map<String, Object> cfg = new HashMap<>();
        cfg.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP);
        cfg.put(ConsumerConfig.GROUP_ID_CONFIG, "it-dlt-empty-" + UUID.randomUUID());
        cfg.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        cfg.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        cfg.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        try (KafkaConsumer<String, byte[]> reader = new KafkaConsumer<>(cfg)) {
            reader.subscribe(Collections.singletonList(dltTopic));
            int seen = 0;
            for (int i = 0; i < 4; i++) {
                seen += reader.poll(Duration.ofMillis(300)).count();
            }
            assertThat(seen).isZero();
        }
    }
}
