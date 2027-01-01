package dev.delivery.controlplane.control;

import java.util.List;
import dev.delivery.evaluator.Snapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Internal mutations only. The caller owns the transaction and publication. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class FlagRules {
    private final JdbcTemplate db;
    private final JsonMapper json;

    public FlagRules(JdbcTemplate db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    public void create(Scope scope, String key, String owner, String description, String salt) {
        Snapshot.requireKey(key);
        Snapshot.requireKey(salt);
        if (owner == null || owner.isBlank() || owner.length() > 64
                || description == null || description.length() > 240) {
            throw new IllegalArgumentException("Invalid flag owner or description");
        }
        int inserted = db.update("""
                INSERT INTO flags (env_id, flag_key, owner_key, description, salt, mode)
                SELECT id, ?, ?, ?, ?, 'OFF' FROM environments
                WHERE tenant_key=? AND project_key=? AND env_key=?
                ON CONFLICT (env_id, flag_key) DO NOTHING
                """, key, owner, description, salt, scope.tenant(), scope.project(), scope.environment());
        if (inserted != 1) {
            throw new IllegalStateException("Unknown environment or reserved flag key");
        }
    }

    public void target(Scope scope, String key, List<String> subjects, List<String> groups) {
        Snapshot.requireKey(key);
        if (!scope.environment().equals("staging")) {
            throw new IllegalArgumentException("Targeting is restricted to staging");
        }
        var targets = new Snapshot.Targeted(subjects, groups);
        int updated = db.update("""
                UPDATE flags f SET mode='TARGETED', audience=?::jsonb, changed_at=clock_timestamp()
                FROM environments e
                WHERE f.env_id=e.id AND e.tenant_key=? AND e.project_key=? AND e.env_key=?
                  AND f.flag_key=? AND f.mode IN ('OFF', 'TARGETED')
                """, json.writeValueAsString(targets), scope.tenant(), scope.project(), scope.environment(), key);
        if (updated != 1) {
            throw new IllegalStateException("Targeting requires an existing OFF or TARGETED flag");
        }
    }
}
