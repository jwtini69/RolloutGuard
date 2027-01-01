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
class FlagRules {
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
        if (!scope.isStaging()) {
            throw new IllegalArgumentException("Targeting is restricted to staging");
        }
        var targets = new Snapshot.Targeted(subjects, groups);
        String audience = json.writeValueAsString(targets);
        int updated = db.update("""
                UPDATE flags f SET mode='TARGETED', audience=?::jsonb, changed_at=clock_timestamp()
                FROM environments e
                WHERE f.env_id=e.id AND e.tenant_key=? AND e.project_key=? AND e.env_key=?
                  AND f.flag_key=? AND f.mode IN ('OFF', 'TARGETED')
                  AND (f.mode <> 'TARGETED' OR f.audience <> ?::jsonb)
                """, audience, scope.tenant(), scope.project(), scope.environment(), key, audience);
        if (updated != 1) {
            throw new IllegalStateException("Targeting requires an existing OFF or TARGETED flag");
        }
    }

    void apply(Scope scope, Command command) {
        switch (command) {
            case Command.Create c -> create(scope, c.flagKey(), c.owner(), c.description(), c.salt());
            case Command.Target t -> target(scope, t.flagKey(), t.subjects(), t.groups());
            case Command.Enable e -> {
                if (!scope.isStaging()) throw new IllegalArgumentException("Only staging supports direct enable");
                transition(scope, e.flagKey(), "ON");
            }
            case Command.Disable d -> transition(scope, d.flagKey(), "OFF");
            case Command.Archive a -> transition(scope, a.flagKey(), "ARCHIVED");
        }
    }

    private void transition(Scope scope, String key, String next) {
        int changed = db.update("""
                UPDATE flags f SET mode=?, audience='{}', changed_at=clock_timestamp()
                FROM environments e
                WHERE f.env_id=e.id AND e.tenant_key=? AND e.project_key=? AND e.env_key=?
                  AND f.flag_key=? AND CASE ?
                      WHEN 'ON' THEN f.mode IN ('OFF','TARGETED')
                      WHEN 'OFF' THEN f.mode IN ('ON','TARGETED')
                      WHEN 'ARCHIVED' THEN f.mode='OFF'
                      ELSE false END
                """, next, scope.tenant(), scope.project(), scope.environment(), key, next);
        if (changed != 1) throw new IllegalStateException("INVALID_TRANSITION");
    }
}
