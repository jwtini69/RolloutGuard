package dev.delivery.controlplane.control;

import dev.delivery.evaluator.Snapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class FlagStore {
    private final JdbcTemplate db;
    private final JsonMapper json;

    FlagStore(JdbcTemplate db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    List<Snapshot.Flag> flags(Scope scope) {
        return db.query("""
                SELECT f.flag_key, f.salt, f.mode, f.audience,
                       r.id, r.state, r.stage, r.epoch
                FROM environments e
                LEFT JOIN flags f ON f.env_id=e.id AND f.mode <> 'ARCHIVED'
                LEFT JOIN rollouts r ON r.env_id=e.id AND r.flag_key=f.flag_key
                    AND r.state IN ('RUNNING','PAUSED')
                WHERE e.tenant_key=? AND e.project_key=? AND e.env_key=?
                ORDER BY f.flag_key
                """, rs -> {
            if (!rs.next()) throw new IllegalStateException("Unknown environment");
            var flags = new ArrayList<Snapshot.Flag>();
            do {
                String key = rs.getString("flag_key");
                if (key == null) break;
                Snapshot.Rule rule = switch (rs.getString("mode")) {
                    case "ON" -> Snapshot.Static.ON;
                    case "OFF" -> Snapshot.Static.OFF;
                    case "TARGETED" -> json.readValue(rs.getString("audience"), Snapshot.Targeted.class);
                    case "ROLLOUT" -> new Snapshot.Rollout(rs.getObject("id", UUID.class),
                            Snapshot.State.valueOf(rs.getString("state")), rs.getInt("stage"),
                            rs.getLong("epoch"), Snapshot.Rollout.threshold(rs.getInt("stage")));
                    default -> throw new IllegalStateException("Unknown flag mode");
                };
                flags.add(new Snapshot.Flag(key, rs.getString("salt"), rule));
            } while (rs.next());
            return flags;
        }, scope.tenant(), scope.project(), scope.environment());
    }
}
