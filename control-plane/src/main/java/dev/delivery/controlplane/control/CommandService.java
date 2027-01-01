package dev.delivery.controlplane.control;

import dev.delivery.controlplane.security.ScopeGrants;
import dev.delivery.evaluator.Snapshot;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class CommandService {
    public record Receipt(String op, long appliedRevision, long auditId) {}
    private record Head(UUID id, long revision) {}

    public static class Conflict extends IllegalStateException {
        final Long currentRevision;

        Conflict(String code) {
            this(code, null);
        }

        Conflict(String code, Long currentRevision) {
            super(code);
            this.currentRevision = currentRevision;
        }
    }

    private final JdbcTemplate db;
    private final FlagRules rules;
    private final FlagStore store;
    private final SnapshotCompiler compiler;
    private final JsonMapper json;

    CommandService(JdbcTemplate db, FlagRules rules, FlagStore store, SnapshotCompiler compiler, JsonMapper json) {
        this.db = db;
        this.rules = rules;
        this.store = store;
        this.compiler = compiler;
        this.json = json;
    }

    @Transactional
    public Receipt execute(Scope scope, long expected, String key, Command command) {
        var identity = ScopeGrants.from(SecurityContextHolder.getContext().getAuthentication());
        if (!identity.allows(scope, command.op())) throw new AccessDeniedException("Operation outside grant");
        Snapshot.requireKey(command.flagKey());
        if (expected < 0 || key == null || !key.matches("[a-zA-Z0-9._-]{8,100}")
                || command.reason() == null || command.reason().isBlank() || command.reason().length() > 240) {
            throw new IllegalArgumentException("Invalid revision, command key or reason");
        }
        ObjectNode body = json.valueToTree(command);
        body.put("op", command.op().name());
        String payload = json.writeValueAsString(body);
        var head = db.queryForObject("""
                SELECT id, revision FROM environments
                WHERE tenant_key=? AND project_key=? AND env_key=? FOR UPDATE
                """, (rs, row) -> new Head(rs.getObject("id", UUID.class), rs.getLong("revision")),
                scope.tenant(), scope.project(), scope.environment());

        // A response may be lost and retried after other edits have already moved the head.
        var replay = replay(head.id(), identity.actor(), key, expected, payload);
        if (replay != null) return replay;
        if (expected != head.revision()) throw new Conflict("STALE_REVISION", head.revision());

        rules.apply(scope, command);
        long next = Math.incrementExact(expected);
        var snapshot = compiler.compile(scope, next, store.load(scope).flags());
        db.update("INSERT INTO snapshots(env_id, revision, payload, wire_payload) VALUES (?, ?, ?::jsonb, ?)",
                head.id(), next, snapshot, snapshot);
        db.update("UPDATE environments SET revision=? WHERE id=?", next, head.id());
        long auditId = db.queryForObject("""
                INSERT INTO audit_events(env_id, before_rev, after_rev, actor, operation, flag_key, reason, details)
                SELECT env_id, ?, ?, ?, ?, flag_key, ?, jsonb_build_object(
                    'mode', mode, 'owner', owner_key, 'description', description)
                FROM flags WHERE env_id=? AND flag_key=? RETURNING id
                """, Long.class, expected, next, identity.actor(), command.op().name(), command.reason(),
                head.id(), command.flagKey());
        var receipt = new Receipt(command.op().name(), next, auditId);
        db.update("""
                INSERT INTO command_receipts(env_id, actor, command_key, expected_rev, command_body, response_body)
                VALUES (?, ?, ?, ?, ?::jsonb, ?::jsonb)
                """, head.id(), identity.actor(), key, expected, payload, json.writeValueAsString(receipt));
        return receipt;
    }

    private Receipt replay(UUID id, String actor, String key, long expected, String payload) {
        return db.query("""
                SELECT expected_rev, command_body = ?::jsonb AS matches, response_body
                FROM command_receipts WHERE env_id=? AND actor=? AND command_key=?
                """, rs -> {
            if (!rs.next()) return null;
            if (rs.getLong("expected_rev") != expected || !rs.getBoolean("matches")) {
                throw new Conflict("COMMAND_KEY_REUSED");
            }
            return json.readValue(rs.getString("response_body"), Receipt.class);
        }, payload, id, actor, key);
    }
}
