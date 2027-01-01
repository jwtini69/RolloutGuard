package dev.delivery.controlplane.control;

import java.util.List;
import dev.delivery.evaluator.Decision;
import dev.delivery.evaluator.EvaluationContext;
import dev.delivery.evaluator.FlagEvaluator;
import dev.delivery.evaluator.Snapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PreviewService {
    private final JdbcTemplate db;
    private final JsonMapper json;

    public PreviewService(JdbcTemplate db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    public Decision evaluate(Scope scope, String key, boolean fallback, EvaluationContext context) {
        Snapshot.requireKey(key);
        // Read the revision and requested rule together, even when the flag is absent.
        Snapshot snapshot = db.queryForObject("""
                SELECT e.revision, f.mode, f.salt, f.audience
                FROM environments e
                LEFT JOIN flags f ON f.env_id=e.id AND f.flag_key=? AND f.mode <> 'ARCHIVED'
                WHERE e.tenant_key=? AND e.project_key=? AND e.env_key=?
                """, (rs, row) -> {
            String mode = rs.getString("mode");
            List<Snapshot.Flag> flags = mode == null ? List.of() : List.of(new Snapshot.Flag(
                    key, rs.getString("salt"), rule(mode, rs.getString("audience"))));
            return new Snapshot(scope.tenant(), scope.project(), scope.environment(), rs.getLong("revision"), flags);
        }, key, scope.tenant(), scope.project(), scope.environment());
        return FlagEvaluator.evaluate(snapshot, key, fallback, context);
    }

    private Snapshot.Rule rule(String mode, String audience) {
        return switch (mode) {
            case "OFF" -> Snapshot.Static.OFF;
            case "ON" -> Snapshot.Static.ON;
            case "TARGETED" -> json.readValue(audience, Snapshot.Targeted.class);
            default -> throw new IllegalStateException("Unsupported stored flag mode: " + mode);
        };
    }
}
