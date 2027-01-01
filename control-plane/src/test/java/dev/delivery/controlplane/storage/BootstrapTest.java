package dev.delivery.controlplane.storage;

import dev.delivery.controlplane.PostgresTestConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "delivery.bootstrap=true")
@Import(PostgresTestConfiguration.class)
@Transactional
class BootstrapTest {
    @Autowired JdbcTemplate db;

    @Test
    void initializesOneEmptySnapshotPerScope() {
        assertThat(db.queryForList("""
                SELECT tenant_key || '/' || project_key || '/' || env_key
                FROM environments e JOIN snapshots s ON s.env_id=e.id AND s.revision=e.revision
                WHERE e.revision=0 AND s.payload=jsonb_build_object(
                    'schemaVersion', 1, 'tenant', tenant_key, 'project', project_key,
                    'environment', env_key, 'revision', 0, 'flags', '[]'::jsonb)
                """, String.class)).containsExactlyInAnyOrder(
                "acme/research/staging", "acme/research/demo-prod", "orbit/research/staging");
    }

    @Test
    void rerunningBootstrapPreservesExistingHistory(@Autowired Bootstrap bootstrap) {
        db.update("""
                INSERT INTO snapshots (env_id, revision, payload)
                SELECT env_id, 1, payload || '{"revision":1}'::jsonb
                FROM snapshots WHERE payload->>'tenant'='acme' AND payload->>'environment'='staging'
                """);
        db.update("UPDATE environments SET revision=1 WHERE tenant_key='acme' AND env_key='staging'");
        bootstrap.run(null);
        assertThat(db.queryForList("SELECT revision FROM environments", Long.class))
                .containsExactlyInAnyOrder(0L, 0L, 1L);
        assertThat(db.queryForObject("SELECT count(*) FROM snapshots", Integer.class)).isEqualTo(4);
    }
}
