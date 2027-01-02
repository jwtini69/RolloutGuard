package dev.delivery.controlplane.control;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.delivery.controlplane.rollout.RolloutCommands;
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
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Receipt(String op, long appliedRevision, long auditId, UUID rolloutId) {}

    public static class Conflict extends IllegalStateException {
        final Long currentRevision;

        public Conflict(String code) {
            this(code, null);
        }

        Conflict(String code, Long currentRevision) {
            super(code);
            this.currentRevision = currentRevision;
        }
    }

    private final JdbcTemplate db;
    private final RolloutCommands rollouts;
    private final FlagRules rules;
    private final ConfigurationPublisher publisher;
    private final JsonMapper json;

    CommandService(JdbcTemplate db, FlagRules rules, RolloutCommands rollouts,
                   ConfigurationPublisher publisher, JsonMapper json) {
        this.rollouts = rollouts;
        this.db = db;
        this.rules = rules;
        this.publisher = publisher;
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
        var head = publisher.lock(scope);

        // A response may be lost and retried after other edits have already moved the head.
        var replay = replay(head.id(), identity.actor(), key, expected, payload);
        if (replay != null) return replay;
        if (expected != head.revision()) throw new Conflict("STALE_REVISION", head.revision());

        UUID rolloutId = switch (command) {
            case Command.FlagEdit edit -> {
                rules.apply(scope, edit);
                yield null;
            }
            case Command.Start start -> rollouts.start(head.id(), start, identity.actor());
            case Command.ChangeRollout change -> rollouts.change(head.id(), change);
            case Command.Disable disable -> rollouts.disable(head.id(), disable.flagKey());
        };
        var change = publisher.publish(head, command, identity.actor(), rolloutId);
        var receipt = new Receipt(command.op().name(), change.revision(), change.auditId(), rolloutId);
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
