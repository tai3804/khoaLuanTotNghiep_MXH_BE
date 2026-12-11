package iuh.fit.commonframework.infrastructure.outbox;

import org.apache.kafka.clients.producer.Callback;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxRelayTest {

    private static final OutboxRelay.Settings SETTINGS = new OutboxRelay.Settings(50, 5_000, 2_000, 24, 24, 168);

    private final OutboxStore store = mock(OutboxStore.class);

    @SuppressWarnings("unchecked")
    private final Producer<String, byte[]> producer = mock(Producer.class);

    private OutboxRelay relay;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ProducerFactory<String, byte[]> factory = mock(ProducerFactory.class);
        when(factory.createProducer()).thenReturn(producer);
        relay = new OutboxRelay(store, new KafkaTemplate<>(factory), () -> {
        }, SETTINGS);
    }

    private static OutboxStore.Claimed row(String topic, int attempts) {
        return new OutboxStore.Claimed(UUID.randomUUID(), topic, null,
                "{\"x\":1}".getBytes(StandardCharsets.UTF_8), Map.of("__TypeId__", "demo.Event"), attempts, Instant.now());
    }

    /** Producer giả: báo ack thành công ngay cho mọi bản tin. */
    private void ackEverything() {
        when(producer.send(any(), any())).thenAnswer(invocation -> {
            ProducerRecord<String, byte[]> record = invocation.getArgument(0);
            Callback callback = invocation.getArgument(1);
            callback.onCompletion(new RecordMetadata(new TopicPartition(record.topic(), 0), 0L, 0, 0L, 0, 0), null);
            return CompletableFuture.completedFuture(null);
        });
    }

    @Test
    void emptyOutboxDoesNothing() {
        when(store.claim(anyInt())).thenReturn(List.of());

        assertThat(relay.drainOnce()).isZero();

        verify(producer, never()).send(any(), any());
    }

    @Test
    void deliversRowsWithOriginalHeadersAndMarksThemSent() {
        OutboxStore.Claimed a = row("post.created", 1);
        OutboxStore.Claimed b = row("notification.in-app.send", 1);
        when(store.claim(anyInt())).thenReturn(List.of(a, b));
        ackEverything();

        assertThat(relay.drainOnce()).isEqualTo(2);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, byte[]>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(producer, times(2)).send(sent.capture(), any());
        assertThat(sent.getAllValues()).extracting(ProducerRecord::topic)
                .containsExactly("post.created", "notification.in-app.send");
        // header __TypeId__ phải đi kèm nguyên vẹn: bên nhận dựa vào nó để giải mã JSON
        assertThat(new String(sent.getAllValues().get(0).headers().lastHeader("__TypeId__").value(), StandardCharsets.UTF_8))
                .isEqualTo("demo.Event");
        verify(store).markSent(List.of(a.id(), b.id()));
        verify(store, never()).markFailed(any(), anyString(), anyInt(), eq(false), anyInt());
    }

    @Test
    void everyRecordCarriesTheOutboxRowIdSoConsumersCanDropRedeliveries() {
        OutboxStore.Claimed a = row("post.created", 1);
        when(store.claim(anyInt())).thenReturn(List.of(a));
        ackEverything();

        relay.drainOnce();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, byte[]>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(producer).send(sent.capture(), any());
        assertThat(new String(sent.getValue().headers().lastHeader("outbox-event-id").value(), StandardCharsets.UTF_8))
                .isEqualTo(a.id().toString());
    }

    @Test
    void anEventThatBecomesDeadIsReportedByTheStoreAndDoesNotBreakTheCycle() {
        OutboxStore.Claimed old = row("post.created", 9);
        when(store.claim(anyInt())).thenReturn(List.of(old));
        when(store.markFailed(any(), anyString(), anyInt(), eq(true), anyInt())).thenReturn(true);
        when(producer.send(any(), any())).thenThrow(new RecordTooLargeException("too large"));

        assertThat(relay.drainOnce()).isEqualTo(1);

        verify(store).markFailed(eq(old.id()), anyString(), anyInt(), eq(true), eq(24));
    }

    @Test
    void kafkaDownStopsTheBatchAfterFirstFailureAndSchedulesRetries() {
        OutboxStore.Claimed a = row("t", 1);
        OutboxStore.Claimed b = row("t", 3);
        OutboxStore.Claimed c = row("t", 10);
        when(store.claim(anyInt())).thenReturn(List.of(a, b, c));
        when(producer.send(any(), any())).thenThrow(new TimeoutException("Topic not present in metadata after 3000 ms"));

        assertThat(relay.drainOnce()).isEqualTo(3);

        verify(producer, times(1)).send(any(), any()); // không chờ thêm 3s cho từng dòng còn lại
        verify(store).markFailed(eq(a.id()), anyString(), eq(2), eq(false), eq(24));
        verify(store).markFailed(eq(b.id()), anyString(), eq(8), eq(false), eq(24));
        verify(store).markFailed(eq(c.id()), anyString(), eq(60), eq(false), eq(24)); // backoff chặn ở 60s
        verify(store).markSent(List.of());
    }

    @Test
    void recordSpecificFailureKillsOnlyThatRow() {
        OutboxStore.Claimed tooBig = row("t", 1);
        OutboxStore.Claimed fine = row("t", 1);
        when(store.claim(anyInt())).thenReturn(List.of(tooBig, fine));
        when(producer.send(any(), any()))
                .thenThrow(new RecordTooLargeException("too large"))
                .thenAnswer(invocation -> {
                    ProducerRecord<String, byte[]> record = invocation.getArgument(0);
                    Callback callback = invocation.getArgument(1);
                    callback.onCompletion(new RecordMetadata(new TopicPartition(record.topic(), 0), 0L, 0, 0L, 0, 0), null);
                    return CompletableFuture.completedFuture(null);
                });

        relay.drainOnce();

        verify(store).markFailed(eq(tooBig.id()), anyString(), anyInt(), eq(true), eq(24)); // permanent -> DEAD
        verify(store).markSent(List.of(fine.id())); // dòng sau vẫn được gửi
    }

    @Test
    void backoffGrowsAndIsCappedAtOneMinute() {
        assertThat(OutboxRelay.backoffSeconds(1)).isEqualTo(2);
        assertThat(OutboxRelay.backoffSeconds(2)).isEqualTo(4);
        assertThat(OutboxRelay.backoffSeconds(5)).isEqualTo(32);
        assertThat(OutboxRelay.backoffSeconds(6)).isEqualTo(60);
        assertThat(OutboxRelay.backoffSeconds(500)).isEqualTo(60);
    }
}
