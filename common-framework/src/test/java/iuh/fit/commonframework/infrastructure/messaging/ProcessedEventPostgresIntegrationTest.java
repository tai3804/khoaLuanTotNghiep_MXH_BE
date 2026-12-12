package iuh.fit.commonframework.infrastructure.messaging;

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
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Chạy trên Postgres thật (cùng cách cấu hình với OutboxPostgresIntegrationTest: schema tạm, tự bỏ qua nếu không kết
 * nối được). Chứng minh trên transaction JPA thật rằng "đã xử lý" và "đã lưu kết quả" cùng sống hoặc cùng chết.
 */
class ProcessedEventPostgresIntegrationTest {

    @Entity
    @Table(name = "processed_probe")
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
    private static final String SCHEMA = "dedupe_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);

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

    private ProcessedEventStore store;
    private IdempotentConsumer consumer;

    @BeforeEach
    void fresh() {
        store = new ProcessedEventStore(dataSource, 7);
        store.initSchema();
        assertThat(store.isAvailable()).isTrue();
        jdbc.update("DELETE FROM processed_event");
        jdbc.update("DELETE FROM processed_probe");
        consumer = new IdempotentConsumer(store, tx, true);
    }

    private void savePost(String note) {
        em.persist(new Probe(UUID.randomUUID(), note));
    }

    private long probes() {
        Long n = jdbc.queryForObject("SELECT count(*) FROM processed_probe", Long.class);
        return n == null ? 0 : n;
    }

    @Test
    void markProcessed_isTrueOnlyTheFirstTime_andPerConsumer() {
        assertThat(store.markProcessed("c1", "evt")).isTrue();
        assertThat(store.markProcessed("c1", "evt")).isFalse();
        assertThat(store.markProcessed("c2", "evt")).isTrue();   // listener khác cùng nhận một sự kiện: độc lập
        assertThat(store.markProcessed("c1", "evt-2")).isTrue();
    }

    @Test
    void duplicateDelivery_appliesTheBusinessEffectExactlyOnce() {
        String id = UUID.randomUUID().toString();

        assertThat(consumer.runOnce("notify", id, () -> savePost("effect"))).isTrue();
        assertThat(consumer.runOnce("notify", id, () -> savePost("effect"))).isFalse();
        assertThat(consumer.runOnce("notify", id, () -> savePost("effect"))).isFalse();

        assertThat(probes()).isEqualTo(1);
    }

    @Test
    void failedAction_rollsBackTheMarkerToo_soTheRetryIsProcessedAsNew() {
        String id = UUID.randomUUID().toString();

        assertThatThrownBy(() -> consumer.runOnce("notify", id, () -> {
            savePost("half-done");
            throw new IllegalStateException("smtp down");
        })).isInstanceOf(IllegalStateException.class);

        // Cả dữ liệu nghiệp vụ lẫn dòng "đã xử lý" đều rollback: nếu dòng đánh dấu còn lại thì lần thử lại sẽ bị coi là trùng
        // và sự kiện mất vĩnh viễn.
        assertThat(probes()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_event", Long.class)).isZero();

        assertThat(consumer.runOnce("notify", id, () -> savePost("retry"))).isTrue();
        assertThat(probes()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_event", Long.class)).isEqualTo(1);
    }

    @Test
    void eventsWithoutId_areNeverDeduplicated() {
        // không có id thì không có transaction bao ngoài; tác dụng nghiệp vụ tự có transaction của nó (như @Transactional)
        consumer.runOnce("notify", (String) null, () -> tx.executeWithoutResult(s -> savePost("a")));
        consumer.runOnce("notify", (String) null, () -> tx.executeWithoutResult(s -> savePost("a")));

        assertThat(probes()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_event", Long.class)).isZero();
    }

    @Test
    void concurrentDuplicates_onlyOneThreadProcesses() throws Exception {
        String id = UUID.randomUUID().toString();
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger executed = new AtomicInteger();
        try {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    if (consumer.runOnce("notify", id, () -> {
                        savePost("once");
                        sleepQuietly(150); // giữ transaction mở để các luồng kia phải chờ khoá của khoá chính
                    })) {
                        executed.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(executed).hasValue(1);
        assertThat(probes()).isEqualTo(1);
    }

    @Test
    void purge_removesOnlyOldRows() {
        store.markProcessed("c", "fresh");
        store.markProcessed("c", "old");
        jdbc.update("UPDATE processed_event SET processed_at = now() - interval '10 days' WHERE event_id = 'old'");

        assertThat(store.purge()).isEqualTo(1);

        assertThat(jdbc.queryForList("SELECT event_id FROM processed_event", String.class)).containsExactly("fresh");
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
