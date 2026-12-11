package iuh.fit.commonframework.infrastructure.outbox;

import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxKafkaTemplateTest {

    private final OutboxStore store = mock(OutboxStore.class);
    private final OutboxRelay relay = mock(OutboxRelay.class);

    @SuppressWarnings("unchecked")
    private final ProducerFactory<String, Object> producerFactory = mock(ProducerFactory.class);

    private final MockProducer<String, Object> directProducer = new MockProducer<String, Object>(true,
            null, new StringSerializer(), objectSerializer());

    private static Serializer<Object> objectSerializer() {
        return (topic, data) -> String.valueOf(data).getBytes(StandardCharsets.UTF_8);
    }

    /** Serializer giả: tạo payload có kích thước cho trước và gắn header __TypeId__ như JsonSerializer. */
    private static Serializer<Object> serializer(byte[] payload) {
        return new Serializer<>() {
            @Override
            public byte[] serialize(String topic, Object data) {
                return payload;
            }

            @Override
            public byte[] serialize(String topic, Headers headers, Object data) {
                headers.add("__TypeId__", "demo.Event".getBytes(StandardCharsets.UTF_8));
                return payload;
            }
        };
    }

    @BeforeEach
    void setUp() {
        when(store.isAvailable()).thenReturn(true);
        when(producerFactory.createProducer()).thenReturn(directProducer);
    }

    @AfterEach
    void cleanTransactionState() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private OutboxKafkaTemplate template(byte[] payload, int maxPayloadBytes) {
        return new OutboxKafkaTemplate(producerFactory, store, relay, serializer(payload), maxPayloadBytes);
    }

    @Test
    void storesEventInOutboxInsteadOfCallingKafka() throws Exception {
        byte[] payload = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);

        CompletableFuture<SendResult<String, Object>> future = template(payload, 1024).send("notification.in-app.send", Map.of("a", 1));

        assertThat(future).isCompleted();
        verify(store).insert(eq("notification.in-app.send"), isNull(), aryEq(payload),
                eq(Map.of("__TypeId__", "demo.Event")));
        verify(producerFactory, never()).createProducer();
        assertThat(directProducer.history()).isEmpty();
        verify(relay).wakeUp(); // không có transaction: đánh thức ngay
    }

    @Test
    void wakesRelayOnlyAfterTransactionCommits() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        template("{}".getBytes(StandardCharsets.UTF_8), 1024).send("topic", "event");

        verify(store).insert(eq("topic"), isNull(), any(), anyMap());
        verify(relay, never()).wakeUp(); // dòng outbox chưa commit nên relay chưa thấy được

        TransactionSynchronizationUtils.triggerAfterCommit();

        verify(relay).wakeUp();
    }

    @Test
    void failedInsertInsideTransactionPropagatesSoBusinessDataRollsBackToo() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        doThrow(new IllegalStateException("db down")).when(store).insert(anyString(), any(), any(), anyMap());

        assertThatThrownBy(() -> template("{}".getBytes(StandardCharsets.UTF_8), 1024).send("topic", "event"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(directProducer.history()).isEmpty();
    }

    @Test
    void failedInsertOutsideTransactionFallsBackToDirectSend() {
        doThrow(new IllegalStateException("db down")).when(store).insert(anyString(), any(), any(), anyMap());

        template("{}".getBytes(StandardCharsets.UTF_8), 1024).send("topic", "event");

        assertThat(directProducer.history()).hasSize(1);
    }

    @Test
    void oversizedPayloadIsSentDirectly() {
        template(new byte[2_000], 1_024).send("post.created", "big");

        verify(store, never()).insert(anyString(), any(), any(), anyMap());
        assertThat(directProducer.history()).hasSize(1);
    }

    @Test
    void unavailableOutboxSendsDirectly() {
        when(store.isAvailable()).thenReturn(false);

        template("{}".getBytes(StandardCharsets.UTF_8), 1_024).send("topic", "event");

        verify(store, never()).insert(anyString(), any(), any(), anyMap());
        assertThat(directProducer.history()).hasSize(1);
    }

    @Test
    void sendDirectlyBypassesOutboxOnlyInsideTheScope() {
        OutboxKafkaTemplate template = template("{}".getBytes(StandardCharsets.UTF_8), 1_024);

        OutboxKafkaTemplate.sendDirectly(() -> template.send("post.created", "with-files"));
        assertThat(directProducer.history()).hasSize(1);
        verify(store, never()).insert(anyString(), any(), any(), anyMap());

        template.send("topic", "after-scope"); // ra khỏi phạm vi thì quay lại outbox
        verify(store).insert(eq("topic"), isNull(), any(), anyMap());
    }

    @Test
    void serializationFailureFallsBackToDirectSend() {
        Serializer<Object> broken = (topic, data) -> {
            throw new ClassCastException("cannot convert");
        };
        OutboxKafkaTemplate template = new OutboxKafkaTemplate(producerFactory, store, relay, broken, 1_024);

        template.send("topic", "event");

        verify(store, never()).insert(anyString(), any(), any(), anyMap());
        assertThat(directProducer.history()).hasSize(1);
    }
}
