package dev.delivery.controlplane.control;

import dev.delivery.evaluator.Snapshot;
import dev.delivery.wire.SnapshotDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class SnapshotCompiler {
    private final JsonMapper json;

    public SnapshotCompiler(JsonMapper json) {
        this.json = json;
    }

    public String compile(Scope scope, long revision, List<Snapshot.Flag> flags) {
        var snapshot = new Snapshot(scope.tenant(), scope.project(), scope.environment(), revision, flags);
        return encode(snapshot);
    }

    String encode(Snapshot snapshot) {
        var root = json.createObjectNode();
        root.put("schemaVersion", 1);
        root.put("tenant", snapshot.tenant());
        root.put("project", snapshot.project());
        root.put("environment", snapshot.environment());
        root.put("revision", snapshot.revision());
        var entries = root.putArray("flags");
        for (var flag : snapshot.flags().stream().sorted(Comparator.comparing(Snapshot.Flag::key)).toList()) {
            var entry = entries.addObject();
            entry.put("key", flag.key());
            entry.put("salt", flag.salt());
            switch (flag.rule()) {
                case Snapshot.Static mode -> entry.put("mode", mode.name());
                case Snapshot.Targeted targets -> {
                    entry.put("mode", "TARGETED");
                    entry.set("subjects", json.valueToTree(targets.subjects()));
                    entry.set("groups", json.valueToTree(targets.groups()));
                }
                case Snapshot.Rollout rollout -> {
                    entry.put("mode", "ROLLOUT");
                    entry.put("assignment", "crc32-ieee-v1");
                    entry.set("rollout", json.valueToTree(rollout));
                }
            }
        }
        byte[] bytes = json.writeValueAsBytes(root);
        checkSize(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void checkSize(byte[] bytes) {
        if (bytes.length > SnapshotDecoder.MAX_BYTES) {
            throw new IllegalArgumentException("Snapshot exceeds 256 KiB");
        }
    }
}
