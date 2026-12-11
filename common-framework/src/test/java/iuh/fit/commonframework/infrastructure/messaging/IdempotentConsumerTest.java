package iuh.fit.commonframework.infrastructure.messaging;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IdempotentConsumerTest {

    private ProcessedEventStore store;
    private PlatformTransactionManager tm;
    private TransactionStatus status;
    private IdempotentConsumer consumer;

    @BeforeEach
    void setUp() {
        store = mock(ProcessedEventStore.class);
        tm = mock(PlatformTransactionManager.class);
        status = mock(TransactionStatus.class);
        when(tm.getTransaction(any())).thenReturn(status);
        when(store.isAvailable()).thenReturn(true);
        consumer = new IdempotentConsumer(store, new TransactionTemplate(tm), true);
    }

    @Test
    void firstDelivery_runsActionAndCommits() {
        when(store.markProcessed("c", "evt-1")).thenReturn(true);
        AtomicInteger runs = new AtomicInteger();

        boolean executed = consumer.runOnce("c", "evt-1".getBytes(StandardCharsets.UTF_8), runs::incrementAndGet);

        assertThat(executed).isTrue();
        assertThat(runs).hasValue(1);
        verify(tm).commit(status);
    }

    @Test
    void duplicateDelivery_isSkipped() {
        when(store.markProcessed("c", "evt-1")).thenReturn(false);
        AtomicInteger runs = new AtomicInteger();

        boolean executed = consumer.runOnce("c", "evt-1", runs::incrementAndGet);

        assertThat(executed).isFalse();
        assertThat(runs).hasValue(0);
    }

    @Test
    void actionFailure_rollsBackAndRethrowsSoTheErrorHandlerCanRetry() {
        when(store.markProcessed("c", "evt-1")).thenReturn(true);

        assertThatThrownBy(() -> consumer.runOnce("c", "evt-1", () -> {
            throw new IllegalStateException("db down");
        })).isInstanceOf(IllegalStateException.class).hasMessage("db down");

        verify(tm).rollback(status);
        verify(tm, never()).commit(any());
    }

    @Test
    void eventWithoutHeader_runsEveryTimeWithoutTouchingTheStore() {
        AtomicInteger runs = new AtomicInteger();

        assertThat(consumer.runOnce("c", (byte[]) null, runs::incrementAndGet)).isTrue();
        assertThat(consumer.runOnce("c", "  ", runs::incrementAndGet)).isTrue();

        assertThat(runs).hasValue(2);
        verify(store, never()).markProcessed(any(), any());
        verifyNoInteractions(tm);
    }

    @Test
    void disabledOrStoreUnavailable_runsActionDirectly() {
        AtomicInteger runs = new AtomicInteger();
        new IdempotentConsumer(store, new TransactionTemplate(tm), false).runOnce("c", "evt-1", runs::incrementAndGet);

        when(store.isAvailable()).thenReturn(false);
        consumer.runOnce("c", "evt-2", runs::incrementAndGet);
        new IdempotentConsumer(store, null, true).runOnce("c", "evt-3", runs::incrementAndGet);

        assertThat(runs).hasValue(3);
        verify(store, never()).markProcessed(any(), any());
    }

    @Test
    void eventId_acceptsBytesStringsAndRejectsBlank() {
        assertThat(IdempotentConsumer.eventId("abc".getBytes(StandardCharsets.UTF_8))).isEqualTo("abc");
        assertThat(IdempotentConsumer.eventId(" abc ")).isEqualTo("abc");
        assertThat(IdempotentConsumer.eventId((String) null)).isNull();
        assertThat(IdempotentConsumer.eventId((byte[]) null)).isNull();
        assertThat(IdempotentConsumer.eventId("")).isNull();
        assertThat(IdempotentConsumer.eventId("x".repeat(100))).hasSize(64);
    }

    @Test
    void safeRecoverer_neverPropagatesAFailureToPublishToTheDeadLetterTopic() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("topic", 0, 7L, "k", "v");
        AtomicInteger published = new AtomicInteger();

        ConsumerErrorHandling.safeRecoverer((r, ex) -> published.incrementAndGet())
                .accept(record, new IllegalStateException("boom"));
        assertThat(published).hasValue(1);

        // Kafka không cho tạo topic .DLT / không với tới được: phải nuốt lỗi (và log ERROR), không được ném ra
        // vì ném ra nghĩa là bản tin bị giao lại mãi và kẹt cả partition.
        ConsumerErrorHandling.safeRecoverer((r, ex) -> {
            throw new IllegalStateException("dlt unavailable");
        }).accept(record, new IllegalStateException("boom"));
    }
}
