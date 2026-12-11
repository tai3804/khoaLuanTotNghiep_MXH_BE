package iuh.fit.commonframework.infrastructure.outbox;

import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import org.apache.kafka.common.serialization.Serializer;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Chạy trên Postgres thật (mặc định localhost:5432, user postgres/root, ghi đè bằng -Doutbox.it.url/-user/-password),
 * trong một schema tạm bị xoá khi xong. Tự bỏ qua nếu không kết nối được.
 *
 * <p>Điểm cần chứng minh nhất: dòng outbox đi cùng số phận với dữ liệu nghiệp vụ JPA (cùng
 * {@link JpaTransactionManager}), tức rollback thì sự kiện không tồn tại, commit thì cả hai cùng tồn tại.
 */
class OutboxPostgresIntegrationTest {

    @Entity
    @Table(name = "outbox_probe")
    public static class Probe {
        @Id
        public UUID id;
        public String note;

        public Probe() {
        }

        Probe(UUID id, String note) {
            this.id = id;
            this.note = note;
        }
    }

    private static final String URL = System.getProperty("outbox.it.url", "jdbc:postgresql://localhost:5432/postgres");
    private static final String USER = System.getProperty("outbox.it.user", "postgres");
    private static final String PASSWORD = System.getProperty("outbox.it.password", "root");
    private static final String SCHEMA = "outbox_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);

    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static LocalContainerEntityManagerFactoryBean emf;
    private static TransactionTemplate tx;
    private static EntityManager em;

    @BeforeAll
    static void connect() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD)) {
            c.createStatement().execute("CREATE SCHEMA " + SCHEMA);
        } catch (Exception ex) {
            assumeTrue(false, "Postgres không dùng được cho integration test: " + ex.getMessage());
        }
        // DriverManagerDataSource không gộp kết nối: nếu JDBC của outbox KHÔNG dùng chung kết nối với transaction JPA
        // thì dòng outbox sẽ sống sót sau rollback và test sẽ đỏ.
        dataSource = new DriverManagerDataSource(URL + (URL.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA, USER, PASSWORD);
        jdbc = new JdbcTemplate(dataSource);

        emf = new LocalContainerEntityManagerFactoryBean();
        emf.setDataSource(dataSource);
        emf.setPackagesToScan(Probe.class.getPackageName());
        emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        Properties props = new Properties();
        props.put("hibernate.hbm2ddl.auto", "create");
        emf.setJpaProperties(props);
        emf.afterPropertiesSet();

        JpaTransactionManager tm = new JpaTransactionManager(emf.getObject());
        tm.afterPropertiesSet();
        tx = new TransactionTemplate(tm);
        em = SharedEntityManagerCreator.createSharedEntityManager(emf.getObject());
    }

    @AfterAll
    static void cleanUp() throws Exception {
        if (emf != null && emf.getObject() != null) {
            emf.getObject().close();
        }
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD)) {
            c.createStatement().execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        } catch (Exception ignored) {
            // không dọn được schema tạm cũng không làm test đỏ
        }
    }

    private OutboxStore store;

    @BeforeEach
    void freshStore() {
        store = new OutboxStore(dataSource, "it-service", 60);
        store.initSchema();
        assertThat(store.isAvailable()).isTrue();
        jdbc.update("DELETE FROM outbox_event");
        jdbc.update("DELETE FROM outbox_probe");
    }

    private long outboxRows() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_event", Long.class);
    }

    private long probeRows() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_probe", Long.class);
    }

    private OutboxKafkaTemplate template(OutboxRelay relay) {
        Serializer<Object> serializer = new Serializer<>() {
            @Override
            public byte[] serialize(String topic, Object data) {
                return ("{\"v\":\"" + data + "\"}").getBytes(StandardCharsets.UTF_8);
            }
        };
        @SuppressWarnings("unchecked")
        ProducerFactory<String, Object> unusedProducerFactory = mock(ProducerFactory.class);
        return new OutboxKafkaTemplate(unusedProducerFactory, store, relay, serializer, 1024);
    }

    @Test
    void sendJoinsTheJpaTransaction_commitKeepsBusinessRowAndEvent() {
        OutboxRelay relay = mock(OutboxRelay.class);
        OutboxKafkaTemplate template = template(relay);

        tx.executeWithoutResult(status -> {
            em.persist(new Probe(UUID.randomUUID(), "committed"));
            template.send("topic.committed", "payload-1");
            verify(relay, never()).wakeUp(); // chưa commit thì chưa đánh thức relay
        });

        assertThat(probeRows()).isEqualTo(1);
        assertThat(outboxRows()).isEqualTo(1);
        verify(relay).wakeUp(); // sau commit mới đánh thức
    }

    @Test
    void sendJoinsTheJpaTransaction_rollbackRemovesBusinessRowAndEvent() {
        OutboxRelay relay = mock(OutboxRelay.class);
        OutboxKafkaTemplate template = template(relay);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            em.persist(new Probe(UUID.randomUUID(), "rolled back"));
            template.send("topic.rolledback", "payload-2");
            throw new IllegalStateException("nghiệp vụ lỗi sau khi đã send");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(probeRows()).isZero();
        assertThat(outboxRows()).as("sự kiện phải rollback cùng nghiệp vụ, không được phát 'ma'").isZero();
        verify(relay, never()).wakeUp();
    }

    /**
     * Đối chứng âm cho test rollback ở trên: nếu OutboxStore dùng một DataSource KHÁC với DataSource của JPA thì insert
     * chạy trên kết nối riêng (tự commit) và dòng outbox sống sót sau rollback. Test này chứng minh phép kiểm tra rollback
     * thật sự phân biệt được hai trường hợp, đồng thời ghi lại ràng buộc: OutboxStore phải nhận đúng bean DataSource
     * mà JPA đang dùng (các service chỉ có một DataSource nên thoả mãn).
     */
    @Test
    void negativeControl_aDifferentDataSourceDoesNotJoinTheTransaction() {
        DriverManagerDataSource other = new DriverManagerDataSource(dataSource.getUrl(), USER, PASSWORD);
        OutboxStore detached = new OutboxStore(other, "it-service", 60);
        @SuppressWarnings("unchecked")
        ProducerFactory<String, Object> unusedProducerFactory = mock(ProducerFactory.class);
        OutboxKafkaTemplate template = new OutboxKafkaTemplate(unusedProducerFactory, detached,
                mock(OutboxRelay.class), (Serializer<Object>) (topic, data) -> "{}".getBytes(StandardCharsets.UTF_8), 1024);
        // available=false cho tới khi initSchema chạy; bảng đã có sẵn nên chỉ cần khởi tạo cờ
        detached.initSchema();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            em.persist(new Probe(UUID.randomUUID(), "rolled back"));
            template.send("topic.leaked", "payload");
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(probeRows()).isZero();
        assertThat(outboxRows()).as("khác DataSource thì dòng outbox KHÔNG rollback cùng").isEqualTo(1);
    }

    @Test
    void sendOutsideTransactionCommitsImmediately() {
        template(mock(OutboxRelay.class)).send("topic.autocommit", "payload-3");

        assertThat(outboxRows()).isEqualTo(1);
    }

    @Test
    void claimLeasesOldestFirstAndSkipsLeasedAndNotYetDueRows() {
        for (int i = 1; i <= 3; i++) {
            store.insert("t" + i, null, ("{\"n\":" + i + "}").getBytes(StandardCharsets.UTF_8), Map.of("__TypeId__", "x.Y"));
        }

        List<OutboxStore.Claimed> first = store.claim(2);
        assertThat(first).extracting(OutboxStore.Claimed::topic).containsExactly("t1", "t2");
        assertThat(first).allSatisfy(row -> {
            assertThat(row.attempts()).isEqualTo(1);
            assertThat(row.headers()).containsEntry("__TypeId__", "x.Y");
        });

        // hai dòng đầu đang được thuê nên lần claim sau chỉ thấy dòng còn lại
        assertThat(store.claim(10)).extracting(OutboxStore.Claimed::topic).containsExactly("t3");
        assertThat(store.claim(10)).isEmpty();
    }

    @Test
    void failedRowIsRetriedAfterBackoffAndPermanentFailureGoesDead() {
        store.insert("retry", null, "{}".getBytes(StandardCharsets.UTF_8), Map.of());
        store.insert("broken", null, "{}".getBytes(StandardCharsets.UTF_8), Map.of());
        List<OutboxStore.Claimed> rows = store.claim(10);
        UUID retry = rows.stream().filter(r -> r.topic().equals("retry")).findFirst().orElseThrow().id();
        UUID broken = rows.stream().filter(r -> r.topic().equals("broken")).findFirst().orElseThrow().id();

        store.markFailed(retry, "kafka down", 3600, false, 24);   // hẹn 1 giờ sau
        store.markFailed(broken, "record too large", 2, true, 24); // lỗi vĩnh viễn

        assertThat(status(retry)).isEqualTo("PENDING");
        assertThat(status(broken)).isEqualTo("DEAD");
        assertThat(store.claim(10)).as("retry chưa đến hạn, broken đã DEAD").isEmpty();

        jdbc.update("UPDATE outbox_event SET next_attempt_at = now() - interval '1 second' WHERE id = ?", retry);
        assertThat(store.claim(10)).extracting(OutboxStore.Claimed::id).containsExactly(retry);
        assertThat(jdbc.queryForObject("SELECT last_error FROM outbox_event WHERE id = ?", String.class, retry))
                .isEqualTo("kafka down");
    }

    @Test
    void expiredLeaseIsClaimableAgainAndStaleEventsDie() {
        store.insert("crashed-relay", null, "{}".getBytes(StandardCharsets.UTF_8), Map.of());
        UUID id = store.claim(10).get(0).id();
        assertThat(store.claim(10)).isEmpty(); // lease còn hạn

        jdbc.update("UPDATE outbox_event SET locked_until = now() - interval '1 second' WHERE id = ?", id);
        List<OutboxStore.Claimed> again = store.claim(10);
        assertThat(again).hasSize(1);
        assertThat(again.get(0).attempts()).isEqualTo(2); // relay chết giữa chừng thì gửi lại (ít nhất một lần)

        jdbc.update("UPDATE outbox_event SET created_at = now() - interval '25 hours' WHERE id = ?", id);
        store.markFailed(id, "still down", 60, false, 24);
        assertThat(status(id)).as("sự kiện quá 24h tuổi bị bỏ").isEqualTo("DEAD");
    }

    @Test
    void markSentAndPurge() {
        store.insert("done", null, "{}".getBytes(StandardCharsets.UTF_8), Map.of());
        UUID id = store.claim(10).get(0).id();
        store.markSent(List.of(id));
        assertThat(status(id)).isEqualTo("SENT");
        assertThat(store.countPending()).isZero();

        assertThat(store.purge(24, 168)).as("vừa gửi xong thì chưa bị xoá").isZero();
        jdbc.update("UPDATE outbox_event SET sent_at = now() - interval '25 hours' WHERE id = ?", id);
        assertThat(store.purge(24, 168)).isEqualTo(1);
        assertThat(outboxRows()).isZero();
    }

    private String status(UUID id) {
        return jdbc.queryForObject("SELECT status FROM outbox_event WHERE id = ?", String.class, id);
    }
}
