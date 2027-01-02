package dev.delivery.controlplane;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestConfiguration {
    @Bean
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18").withInitScript("runtime-role.sql");
    }

    @Bean
    DynamicPropertyRegistrar connections(PostgreSQLContainer postgres) {
        return properties -> {
            properties.add("spring.datasource.url", postgres::getJdbcUrl);
            properties.add("spring.datasource.password", () -> "test-runtime");
            properties.add("spring.flyway.user", postgres::getUsername);
            properties.add("spring.flyway.password", postgres::getPassword);
        };
    }

    /** Only test setup and cleanup can use the migration owner. */
    public record FixtureOwner(JdbcTemplate db) {
        public void reset() {
            db.execute("TRUNCATE audit_events, command_receipts, flags, rollouts");
            db.update("DELETE FROM snapshots WHERE revision>0");
            db.update("UPDATE environments SET revision=0");
        }
    }

    @Bean
    FixtureOwner fixtureOwner(PostgreSQLContainer postgres) {
        return new FixtureOwner(new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())));
    }
}
