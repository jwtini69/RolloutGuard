package dev.delivery.controlplane.storage;

import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "delivery.bootstrap", havingValue = "true")
public class Bootstrap implements ApplicationRunner {
    private final JdbcTemplate db;

    public Bootstrap(JdbcTemplate db) {
        this.db = db;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seed("acme", "staging");
        seed("acme", "demo-prod");
        seed("orbit", "staging");
    }

    private void seed(String tenant, String environment) {
        // Only a newly inserted environment can receive a new revision zero.
        db.update("""
                WITH created AS (
                    INSERT INTO environments (id, tenant_key, project_key, env_key)
                    VALUES (?, ?, 'research', ?)
                    ON CONFLICT (tenant_key, project_key, env_key) DO NOTHING
                    RETURNING *
                )
                INSERT INTO snapshots (env_id, revision, payload)
                SELECT id, revision, jsonb_build_object(
                    'schemaVersion', 1, 'tenant', tenant_key, 'project', project_key,
                    'environment', env_key, 'revision', revision, 'flags', '[]'::jsonb)
                FROM created
                """, UUID.randomUUID(), tenant, environment);
    }
}
