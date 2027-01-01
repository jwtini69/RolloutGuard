package dev.delivery.controlplane.control;

import dev.delivery.evaluator.Snapshot;
import java.util.ArrayList;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class PublishedSnapshots {
    public record Published(long revision, String payload) {}

    private final JdbcTemplate db;
    private final JsonMapper json;
    private final SnapshotCompiler compiler;

    public PublishedSnapshots(JdbcTemplate db, JsonMapper json, SnapshotCompiler compiler) {
        this.db = db;
        this.json = json;
        this.compiler = compiler;
    }

    public Published current(Scope scope) {
        return db.queryForObject("""
                SELECT e.revision, s.wire_payload,
                       CASE WHEN s.wire_payload IS NULL THEN s.payload END AS original
                FROM environments e JOIN snapshots s ON s.env_id=e.id AND s.revision=e.revision
                WHERE e.tenant_key=? AND e.project_key=? AND e.env_key=?
                """, (rs, row) -> {
            long revision = rs.getLong("revision");
            String payload = rs.getString("wire_payload");
            if (payload == null) {
                // Revision zero and snapshots published before migration V2.1 only have JSONB.
                var legacy = decode(scope, new Published(revision, rs.getString("original")));
                payload = compiler.compile(scope, revision, legacy.flags());
            }
            return new Published(revision, payload);
        }, scope.tenant(), scope.project(), scope.environment());
    }

    Snapshot decode(Scope scope, Published published) {
        var root = json.readTree(published.payload());
        if (root.path("schemaVersion").asInt() != 1 || root.path("revision").asLong() != published.revision()
                || !root.path("flags").isArray() || !scope.tenant().equals(root.path("tenant").asString())
                || !scope.project().equals(root.path("project").asString())
                || !scope.environment().equals(root.path("environment").asString())) {
            throw new IllegalStateException("Inconsistent published snapshot");
        }
        var flags = new ArrayList<Snapshot.Flag>();
        for (JsonNode entry : root.get("flags")) {
            Snapshot.Rule rule = switch (entry.get("mode").asString()) {
                case "OFF" -> Snapshot.Static.OFF;
                case "ON" -> Snapshot.Static.ON;
                case "TARGETED" -> new Snapshot.Targeted(
                        entry.get("subjects").values().stream().map(JsonNode::asString).toList(),
                        entry.get("groups").values().stream().map(JsonNode::asString).toList());
                case "ROLLOUT" -> {
                    if (!"crc32-ieee-v1".equals(entry.path("assignment").asString())) {
                        throw new IllegalStateException("Unknown assignment");
                    }
                    yield json.treeToValue(entry.get("rollout"), Snapshot.Rollout.class);
                }
                default -> throw new IllegalStateException("Unknown published flag mode");
            };
            flags.add(new Snapshot.Flag(entry.get("key").asString(), entry.get("salt").asString(), rule));
        }
        return new Snapshot(scope.tenant(), scope.project(), scope.environment(), published.revision(), flags);
    }
}
