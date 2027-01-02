package dev.delivery.controlplane.control;

import dev.delivery.evaluator.Snapshot;
import dev.delivery.wire.SnapshotDecoder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class PublishedSnapshots {
    public record Published(long revision, String payload) {}
    private record Stored(long revision, String wire, String legacy) {}

    private final JdbcTemplate db;
    private final JsonMapper json;
    private final SnapshotCompiler compiler;

    public PublishedSnapshots(JdbcTemplate db, JsonMapper json, SnapshotCompiler compiler) {
        this.db = db;
        this.json = json;
        this.compiler = compiler;
    }

    public Published current(Scope scope) {
        var stored = read(scope);
        String payload = stored.wire() != null ? stored.wire() : compiler.encode(decode(scope, stored));
        return new Published(stored.revision(), payload);
    }

    Snapshot snapshot(Scope scope) {
        return decode(scope, read(scope));
    }

    private Stored read(Scope scope) {
        return db.queryForObject("""
                SELECT e.revision, s.wire_payload,
                       CASE WHEN s.wire_payload IS NULL THEN s.payload END AS original
                FROM environments e JOIN snapshots s ON s.env_id=e.id AND s.revision=e.revision
                WHERE e.tenant_key=? AND e.project_key=? AND e.env_key=?
                """, (rs, row) -> new Stored(rs.getLong("revision"), rs.getString("wire_payload"),
                        rs.getString("original")), scope.tenant(), scope.project(), scope.environment());
    }

    private Snapshot decode(Scope scope, Stored stored) {
        try {
            // JSONB adds whitespace. Apply the wire limit to compact JSON for legacy rows.
            String payload = stored.wire() != null ? stored.wire()
                    : json.writeValueAsString(json.readTree(stored.legacy()));
            var snapshot = SnapshotDecoder.decode(payload, scope.tenant(), scope.project(), scope.environment());
            if (snapshot.revision() != stored.revision()) throw new IllegalStateException("Wrong stored revision");
            return snapshot;
        } catch (JacksonException | IllegalArgumentException | ArithmeticException ex) {
            throw new IllegalStateException("Inconsistent published snapshot", ex);
        }
    }
}
