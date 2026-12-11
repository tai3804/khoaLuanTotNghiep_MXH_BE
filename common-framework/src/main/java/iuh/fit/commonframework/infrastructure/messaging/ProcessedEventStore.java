package iuh.fit.commonframework.infrastructure.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Sổ ghi nhận các sự kiện Kafka đã xử lý (bảng {@code processed_event}), phục vụ chống xử lý trùng phía consumer.
 *
 * <p>Outbox giao sự kiện <b>ít nhất một lần</b>, nên cùng một sự kiện có thể tới consumer hai lần (relay chết sau khi
 * Kafka đã nhận nhưng trước khi đánh dấu SENT, rebalance giữa chừng...). Mỗi sự kiện qua outbox mang header
 * {@code outbox-event-id}; consumer ghi cặp {@code (consumer, event_id)} vào bảng này <b>trong cùng transaction với tác
 * dụng nghiệp vụ</b> (xem {@link IdempotentConsumer}), nên "đã xử lý" và "đã lưu kết quả" luôn đi cùng nhau.
 *
 * <p>Dùng JDBC thuần trên cùng {@link DataSource} để câu lệnh INSERT nằm trong transaction JPA đang mở của luồng gọi.
 */
@Slf4j
public class ProcessedEventStore {

    private static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS processed_event (
                consumer     varchar(150) NOT NULL,
                event_id     varchar(64)  NOT NULL,
                processed_at timestamptz  NOT NULL DEFAULT now(),
                PRIMARY KEY (consumer, event_id)
            )""";

    private static final String CREATE_INDEX = """
            CREATE INDEX IF NOT EXISTS idx_processed_event_at ON processed_event (processed_at)""";

    private static final long PURGE_EVERY_MS = TimeUnit.HOURS.toMillis(1);

    private final JdbcTemplate jdbc;
    private final int keepDays;
    private final AtomicLong nextPurgeAt = new AtomicLong(System.currentTimeMillis() + PURGE_EVERY_MS);
    private volatile boolean available;

    public ProcessedEventStore(DataSource dataSource, int keepDays) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.keepDays = Math.max(1, keepDays);
    }

    /** {@code false}: không tạo/đọc được bảng, consumer sẽ xử lý không kiểm tra trùng (như trước đây). */
    public boolean isAvailable() {
        return available;
    }

    /** Tạo bảng nếu chưa có; không ném lỗi (thất bại thì chỉ mất tính năng chống trùng, service vẫn khởi động). */
    public void initSchema() {
        for (int attempt = 1; attempt <= 3 && !available; attempt++) {
            try {
                String existing = jdbc.queryForObject("SELECT to_regclass('processed_event')::text", String.class);
                if (existing == null) {
                    jdbc.execute(CREATE_TABLE);
                    jdbc.execute(CREATE_INDEX);
                }
                available = true;
            } catch (DataAccessException ex) {
                try {
                    // Service khác vừa tạo xong cùng lúc: bảng đã có thì coi như thành công.
                    jdbc.queryForList("SELECT 1 FROM processed_event LIMIT 1");
                    available = true;
                } catch (DataAccessException ignored) {
                    log.warn("processed_event schema init attempt {} failed: {}", attempt, ex.getMostSpecificCause().getMessage());
                    try {
                        Thread.sleep(300L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        if (available) {
            log.info("Consumer de-duplication ready (table processed_event, keep {} days)", keepDays);
        } else {
            log.error("Consumer de-duplication UNAVAILABLE: table processed_event could not be created. "
                    + "Duplicate Kafka events will be processed twice.");
        }
    }

    /**
     * Ghi nhận sự kiện đã xử lý. Trả {@code true} nếu đây là lần đầu (cứ xử lý), {@code false} nếu đã có (trùng, bỏ qua).
     * Chạy trong transaction hiện tại của luồng gọi; nếu có transaction khác đang cùng ghi cặp này thì chờ nó kết thúc.
     */
    public boolean markProcessed(String consumer, String eventId) {
        return jdbc.update("INSERT INTO processed_event (consumer, event_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                consumer, eventId) == 1;
    }

    /** Xoá bản ghi cũ, tối đa mỗi giờ một lần. Gọi NGOÀI transaction nghiệp vụ (lỗi ở đây không được làm hỏng nó). */
    public void purgeIfDue() {
        long due = nextPurgeAt.get();
        long now = System.currentTimeMillis();
        if (now < due || !nextPurgeAt.compareAndSet(due, now + PURGE_EVERY_MS)) {
            return;
        }
        try {
            int removed = purge();
            if (removed > 0) {
                log.info("processed_event purge removed {} old rows", removed);
            }
        } catch (RuntimeException ex) {
            log.warn("processed_event purge failed: {}", ex.toString());
        }
    }

    int purge() {
        return jdbc.update("""
                DELETE FROM processed_event WHERE (consumer, event_id) IN (
                    SELECT consumer, event_id FROM processed_event
                     WHERE processed_at < now() - (? * interval '1 day')
                     LIMIT 5000)""", (double) keepDays);
    }
}
