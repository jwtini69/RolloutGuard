package dev.delivery.controlplane.control;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The caller owns the transaction from the environment lock through the command receipt. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class ConfigurationPublisher {
    record Head(Scope scope, UUID id, long revision) {}
    record Change(long revision, long auditId) {}

    private final JdbcTemplate db;
    private final FlagStore store;
    private final SnapshotCompiler compiler;

    ConfigurationPublisher(JdbcTemplate db, FlagStore store, SnapshotCompiler compiler) {
        this.db = db;
        this.store = store;
        this.compiler = compiler;
    }

    Head lock(Scope scope) {
        return db.queryForObject("""
                SELECT id, revision FROM environments
                WHERE tenant_key=? AND project_key=? AND env_key=? FOR UPDATE
                """, (rs, row) -> new Head(scope, rs.getObject("id", UUID.class), rs.getLong("revision")),
                scope.tenant(), scope.project(), scope.environment());
    }

    Change publish(Head head, Command command, String actor, UUID rolloutId) {
        long next = Math.incrementExact(head.revision());
        String snapshot = compiler.compile(head.scope(), next, store.flags(head.scope()));
        db.update("INSERT INTO snapshots(env_id, revision, payload, wire_payload) VALUES (?, ?, ?::jsonb, ?)",
                head.id(), next, snapshot, snapshot);
        db.update("UPDATE environments SET revision=? WHERE id=?", next, head.id());
        long auditId = db.queryForObject("""
                INSERT INTO audit_events(env_id, before_rev, after_rev, actor, operation, flag_key,
                                         rollout_id, reason, details)
                SELECT env_id, ?, ?, ?, ?, flag_key, ?, ?, jsonb_build_object(
                    'mode', mode, 'owner', owner_key, 'description', description)
                FROM flags WHERE env_id=? AND flag_key=? RETURNING id
                """, Long.class, head.revision(), next, actor, command.op().name(), rolloutId, command.reason(),
                head.id(), command.flagKey());
        return new Change(next, auditId);
    }
}
