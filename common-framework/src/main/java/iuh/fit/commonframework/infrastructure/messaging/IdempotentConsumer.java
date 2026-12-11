package iuh.fit.commonframework.infrastructure.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;

/**
 * Bọc phần xử lý của một Kafka listener để một sự kiện chỉ có tác dụng <b>một lần</b>, dù bị giao nhiều lần.
 *
 * <pre>{@code
 * @KafkaListener(...)
 * void handle(MyEvent e, @Header(name = IdempotentConsumer.EVENT_ID_HEADER, required = false) byte[] eventId) {
 *     idempotentConsumer.runOnce("my-listener", eventId, () -> service.apply(e));
 * }
 * }</pre>
 *
 * <p><b>Tham số header phải khai báo kiểu {@code byte[]} (hoặc {@code String}), TUYỆT ĐỐI không dùng {@code Object}:</b>
 * Spring Kafka gán tham số kiểu {@code Object} cho đối tượng "provided" đầu tiên (chính {@code ConsumerRecord}) thay vì
 * đọc header, khiến mọi sự kiện có cùng một "id" và bị coi là trùng nhau.
 *
 * <p>Cách hoạt động: trong MỘT transaction, ghi {@code (consumer, eventId)} vào {@code processed_event} rồi chạy
 * {@code action}. Ghi thất bại vì đã có dòng đó nghĩa là sự kiện đã xử lý xong ở lần trước: bỏ qua. {@code action}
 * ném lỗi thì cả transaction (kể cả dòng ghi nhận) rollback và lỗi được ném tiếp ra ngoài để error handler của
 * Kafka thử lại hoặc chuyển vào DLT; lần thử sau vẫn được xử lý như mới.
 *
 * <p>Sự kiện không có header {@code outbox-event-id} (gửi thẳng không qua outbox, hoặc sự kiện cũ) thì chạy luôn, không
 * kiểm tra trùng. Tên {@code consumer} nên khác nhau giữa các listener để hai listener cùng nhận một sự kiện không đè nhau.
 *
 * <p>Chỉ nên dùng cho tác dụng nằm trong DB (giữ kết nối trong suốt {@code action}); việc gọi dịch vụ ngoài chậm như
 * gửi email không nên bọc ở đây vì pool kết nối rất nhỏ.
 */
@Slf4j
public class IdempotentConsumer {

    /** Header do {@code OutboxRelay} gắn vào mỗi bản tin: id dòng outbox, ổn định qua mọi lần gửi lại. */
    public static final String EVENT_ID_HEADER = "outbox-event-id";

    private static final int MAX_EVENT_ID_LENGTH = 64;

    private final ProcessedEventStore store;
    private final TransactionTemplate transaction;
    private final boolean enabled;

    public IdempotentConsumer(ProcessedEventStore store, TransactionTemplate transaction, boolean enabled) {
        this.store = store;
        this.transaction = transaction;
        this.enabled = enabled;
    }

    /** Giá trị header Kafka là {@code byte[]}: dùng bản này trong listener. */
    public boolean runOnce(String consumer, byte[] eventIdHeader, Runnable action) {
        return runOnce(consumer, eventId(eventIdHeader), action);
    }

    /**
     * @return {@code true} nếu {@code action} đã chạy, {@code false} nếu sự kiện trùng nên bị bỏ qua.
     */
    public boolean runOnce(String consumer, String eventIdHeader, Runnable action) {
        String eventId = eventId(eventIdHeader);
        if (!enabled || eventId == null || transaction == null || !store.isAvailable()) {
            action.run();
            return true;
        }
        Boolean ran = transaction.execute(status -> {
            if (!store.markProcessed(consumer, eventId)) {
                return Boolean.FALSE;
            }
            action.run();
            return Boolean.TRUE;
        });
        boolean executed = Boolean.TRUE.equals(ran);
        if (!executed) {
            log.info("Skip duplicate event {} for consumer '{}' (already processed)", eventId, consumer);
        }
        store.purgeIfDue();
        return executed;
    }

    /** Id sự kiện từ header Kafka ({@code byte[]}); {@code null} nếu không có hoặc rỗng. */
    public static String eventId(byte[] header) {
        return header == null ? null : eventId(new String(header, StandardCharsets.UTF_8));
    }

    public static String eventId(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String id = header.trim();
        return id.length() > MAX_EVENT_ID_LENGTH ? id.substring(0, MAX_EVENT_ID_LENGTH) : id;
    }
}
