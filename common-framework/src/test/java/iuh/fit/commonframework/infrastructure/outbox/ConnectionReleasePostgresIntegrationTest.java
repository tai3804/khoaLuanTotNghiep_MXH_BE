package iuh.fit.commonframework.infrastructure.outbox;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.DriverManager;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Pool 1 kết nối + open-in-view: sau một truy vấn JPA, request vẫn phải xin được kết nối cho JdbcTemplate
 * (outbox, RAG, embedding). Trước đây Hibernate giữ kết nối đến hết request nên chờ đủ connection-timeout 30 giây.
 */
class ConnectionReleasePostgresIntegrationTest {

    @Entity
    @Table(name = "release_probe")
    public static class ReleaseProbe {
        @Id
        Long id;
        String name;

        public String getName() {
            return name;
        }
    }

    private static final String URL = System.getProperty("outbox.it.url", "jdbc:postgresql://localhost:5432/postgres");
    private static final String USER = System.getProperty("outbox.it.user", "postgres");
    private static final String PASSWORD = System.getProperty("outbox.it.password", "root");
    private static final String SCHEMA = "release_it_" + System.nanoTime();

    @Test
    void jdbcAfterJpaQueryGetsTheOnlyConnectionAndLazyLoadStillWorks() throws Exception {
        try (var c = DriverManager.getConnection(URL, USER, PASSWORD)) {
            c.createStatement().execute("CREATE SCHEMA " + SCHEMA);
        } catch (Exception ex) {
            assumeTrue(false, "Postgres không dùng được cho integration test: " + ex.getMessage());
        }

        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-common.yaml"));
        Properties jpa = new Properties();
        yaml.getObject().forEach((key, value) -> {
            if (key.toString().startsWith("spring.jpa.properties.")) {
                jpa.put(key.toString().substring("spring.jpa.properties.".length()), value);
            }
        });
        jpa.put("hibernate.hbm2ddl.auto", "create");

        try (var dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl(URL + (URL.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA);
            dataSource.setUsername(USER);
            dataSource.setPassword(PASSWORD);
            dataSource.setMaximumPoolSize(1);
            dataSource.setConnectionTimeout(2_000);

            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan(getClass().getPackageName());
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaProperties(jpa);
            factory.afterPropertiesSet();
            EntityManagerFactory emf = factory.getObject();

            var tx = new TransactionTemplate(new JpaTransactionManager(emf));
            tx.setReadOnly(true);
            var jdbc = new JdbcTemplate(dataSource);
            jdbc.update("INSERT INTO release_probe (id, name) VALUES (1, 'x')");

            // Giống open-in-view: một EntityManager sống suốt request
            EntityManager em = emf.createEntityManager();
            TransactionSynchronizationManager.bindResource(emf, new EntityManagerHolder(em));
            try {
                tx.executeWithoutResult(s -> em.createQuery("select count(p) from "
                        + ReleaseProbe.class.getName() + " p").getSingleResult());

                assertThat(jdbc.queryForObject("SELECT count(*) FROM release_probe", Long.class)).isEqualTo(1);
                assertThat(em.getReference(ReleaseProbe.class, 1L).getName()).isEqualTo("x");
                assertThat(jdbc.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
            } finally {
                TransactionSynchronizationManager.unbindResource(emf);
                em.close();
                emf.close();
            }
        } finally {
            try (var c = DriverManager.getConnection(URL, USER, PASSWORD)) {
                c.createStatement().execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
            }
        }
    }
}
