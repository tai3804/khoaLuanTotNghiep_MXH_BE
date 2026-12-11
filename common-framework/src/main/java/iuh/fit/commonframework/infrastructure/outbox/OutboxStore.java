package iuh.fit.commonframework.infrastructure.outbox;

import com.github.f4b6a3.uuid.UuidCreator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lớp truy cập bảng {@code outbox_event} bằng JDBC thuần.
 *
 * <p>Dùng JDBC thay vì JPA để (1) không phải đăng ký thêm entity ở từng service, (2) câu lệnh INSERT chạy ngay trên cùng
 * kết nối của transaction nghiệp vụ đang mở ({@code JpaTransactionManager} chia sẻ kết nối cho {@link DataSource} cùng
 * loại), tức sự kiện được commit/rollback cùng dữ liệu nghiệp vụ.
 *
 * <p>Bảng dùng chung cho mọi service (cùng một CSDL); mỗi service chỉ đọc/xử lý dòng có {@code source_service} của mình.
 */
@Slf4j
public class OutboxStore {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_DEAD = "DEAD";

    private static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS outbox_event (
                id              uuid PRIMARY KEY,
                source_service  varchar(100) NOT NULL,
                topic           varchar(255) NOT NULL,
                message_key     varchar(255),
                payload         text NOT NULL,
                headers         text,
                status          varchar(16) NOT NULL DEFAULT 'PENDING',
                attempts        integer NOT NULL DEFAULT 0,
                created_at      timestamptz NOT NULL DEFAULT now(),
                next_attempt_at timestamptz NOT NULL DEFAULT now(),
                locked_until    timestamptz,
                sent_at         timestamptz,
                last_error      varchar(500)
            )""";

    private static final String CREATE_INDEX = """
            CREATE INDEX IF NOT EXISTS idx_outbox_event_pending
                ON outbox_event (source_service, next_attempt_at) WHERE status = 'PENDING'""";

    /** Một dòng outbox đã được relay "thuê" (claim) để gửi. */
    public record Claimed(UUID id, String topic, String key, byte[] payload, Map<String, String> headers,
                          int attempts, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;
    private final String source;
    private final int leaseSeconds;
    private volatile boolean available;

    public OutboxStore(DataSource dataSource, String source, int leaseSeconds) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.source = source;
        this.leaseSeconds = leaseSeconds;
    }

    public String source() {
        return source;
    }

    /** {@code false} nghĩa là không tạo/đọc được bảng outbox: template sẽ gửi thẳng Kafka như trước đây. */
    public boolean isAvailable() {
        return available;
    }

    /**
     * Tạo bảng nếu chưa có. Không ném lỗi: nếu thất bại thì outbox tự tắt (và log ERROR) thay vì làm service không khởi
     * động được. Nhiều service khởi động cùng lúc có thể đụng nhau ở {@code CREATE ... IF NOT EXISTS}, nên thử lại vài lần.
     */
    public void initSchema() {
        for (int attempt = 1; attempt <= 3 && !available; attempt++) {
            try {
                String existing = jdbc.queryForObject("SELECT to_regclass('outbox_event')::text", String.class);
                if (existing == null) {
                    jdbc.execute(CREATE_TABLE);
                    jdbc.execute(CREATE_INDEX);
                }
                available = true;
            } catch (DataAccessException ex) {
                try {
                    // Service khác có thể vừa tạo xong cùng lúc: bảng đã tồn tại thì coi như thành công.
                    jdbc.queryForList("SELECT 1 FROM outbox_event LIMIT 1");
                    available = true;
                } catch (DataAccessException ignored) {
                    log.warn("Outbox schema init attempt {} failed: {}", attempt, rootMessage(ex));
                    sleep(300L * attempt);
                }
            }
        }
        if (available) {
            log.info("Transactional outbox ready (table outbox_event, source '{}')", source);
        } else {
            log.error("Transactional outbox UNAVAILABLE for '{}': table outbox_event could not be created. "
                    + "Kafka events will be sent directly and can be lost if Kafka is down.", source);
        }
    }

    /** Ghi một sự kiện. Chạy trong transaction hiện tại của luồng gọi nếu có, ngược lại tự commit ngay. */
    public void insert(String topic, String key, byte[] payload, Map<String, String> headers) {
        jdbc.update("INSERT INTO outbox_event (id, source_service, topic, message_key, payload, headers) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                UuidCreator.getTimeOrderedEpoch(), source, topic, key,
                new String(payload, StandardCharsets.UTF_8), encodeHeaders(headers));
    }

    /**
     * Thuê tối đa {@code limit} dòng đang chờ gửi, mỗi dòng có thời hạn {@code leaseSeconds} giây. Hết hạn mà chưa được
     * đánh dấu xong (relay chết giữa chừng) thì dòng tự được thuê lại. {@code SKIP LOCKED} cho phép nhiều instance chạy
     * song song mà không giẫm chân nhau. Kết quả được trả theo thứ tự thời gian tạo.
     */
    public List<Claimed> claim(int limit) {
        List<Claimed> rows = new ArrayList<>(jdbc.query("""
                        WITH picked AS (
                            SELECT id FROM outbox_event
                             WHERE source_service = ? AND status = 'PENDING' AND next_attempt_at <= now()
                               AND (locked_until IS NULL OR locked_until < now())
                             ORDER BY created_at
                             LIMIT ?
                               FOR UPDATE SKIP LOCKED)
                        UPDATE outbox_event e
                           SET locked_until = now() + (? * interval '1 second'), attempts = e.attempts + 1
                          FROM picked
                         WHERE e.id = picked.id
                        RETURNING e.id, e.topic, e.message_key, e.payload, e.headers, e.attempts, e.created_at""",
                (rs, i) -> new Claimed(
                        rs.getObject("id", UUID.class),
                        rs.getString("topic"),
                        rs.getString("message_key"),
                        rs.getString("payload").getBytes(StandardCharsets.UTF_8),
                        decodeHeaders(rs.getString("headers")),
                        rs.getInt("attempts"),
                        rs.getTimestamp("created_at").toInstant()),
                source, limit, (double) leaseSeconds));
        rows.sort(Comparator.comparing(Claimed::createdAt));
        return rows;
    }

    public void markSent(List<UUID> ids) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("UPDATE outbox_event SET status = 'SENT', sent_at = now(), locked_until = NULL, "
                        + "last_error = NULL WHERE id = ?",
                ids, ids.size(), (ps, id) -> ps.setObject(1, id));
    }

    /**
     * Ghi nhận gửi lỗi: hẹn thử lại sau {@code retryInSeconds} giây. Chuyển sang DEAD nếu lỗi không thể khắc phục
     * ({@code permanent}) hoặc sự kiện đã quá {@code deadAfterHours} giờ tuổi (thông báo quá cũ không còn giá trị).
     *
     * @return {@code true} nếu dòng vừa chuyển sang DEAD (sự kiện bị bỏ), để bên gọi cảnh báo.
     */
    public boolean markFailed(UUID id, String error, int retryInSeconds, boolean permanent, int deadAfterHours) {
        List<String> status = jdbc.queryForList("""
                        UPDATE outbox_event
                           SET status = CASE WHEN ? OR created_at < now() - (? * interval '1 hour')
                                             THEN 'DEAD' ELSE 'PENDING' END,
                               locked_until = NULL,
                               next_attempt_at = now() + (? * interval '1 second'),
                               last_error = ?
                         WHERE id = ?
                     RETURNING status""",
                String.class, permanent, (double) deadAfterHours, (double) retryInSeconds, truncate(error, 500), id);
        return !status.isEmpty() && STATUS_DEAD.equals(status.get(0));
    }

    /** Xoá dòng đã gửi quá {@code keepSentHours} giờ và dòng DEAD quá {@code keepDeadHours} giờ. */
    public int purge(int keepSentHours, int keepDeadHours) {
        return jdbc.update("""
                        DELETE FROM outbox_event WHERE id IN (
                            SELECT id FROM outbox_event
                             WHERE source_service = ?
                               AND ((status = 'SENT' AND sent_at < now() - (? * interval '1 hour'))
                                 OR (status = 'DEAD' AND created_at < now() - (? * interval '1 hour')))
                             LIMIT 1000)""",
                source, (double) keepSentHours, (double) keepDeadHours);
    }

    /** Số dòng DEAD (sự kiện đã bị bỏ vì không gửi được) còn lưu lại, để cảnh báo vận hành. */
    public long countDead() {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE source_service = ? AND status = 'DEAD'",
                Long.class, source);
        return n == null ? 0 : n;
    }

    public long countPending() {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE source_service = ? AND status = 'PENDING'",
                Long.class, source);
        return n == null ? 0 : n;
    }

    // ---- header <-> text ----

    static String encodeHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        headers.forEach((name, value) -> {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(name, StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8));
        });
        return sb.toString();
    }

    static Map<String, String> decodeHeaders(String encoded) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (encoded == null || encoded.isEmpty()) {
            return headers;
        }
        for (String pair : encoded.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            headers.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return headers;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String rootMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
