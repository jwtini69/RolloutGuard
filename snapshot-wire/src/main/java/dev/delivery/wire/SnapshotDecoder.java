package dev.delivery.wire;

import dev.delivery.evaluator.Snapshot;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Validate the full wire document before any flag becomes visible. */
public final class SnapshotDecoder {
    public static final int MAX_BYTES = 256 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private SnapshotDecoder() {}

    public static Snapshot decode(String payload, String tenant, String project, String environment) {
        require(payload.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES);
        var root = JSON.readTree(payload);
        fields(root, "schemaVersion", "tenant", "project", "environment", "revision", "flags");
        require(number(root, "schemaVersion") == 1
                && text(root, "tenant").equals(tenant)
                && text(root, "project").equals(project)
                && text(root, "environment").equals(environment));
        var entries = root.get("flags");
        require(entries.isArray() && entries.size() <= 100);
        var flags = new ArrayList<Snapshot.Flag>();
        for (var flag : entries) {
            String key = text(flag, "key");
            if (!flags.isEmpty()) require(flags.getLast().key().compareTo(key) < 0);
            flags.add(new Snapshot.Flag(key, text(flag, "salt"), rule(flag)));
        }
        return new Snapshot(tenant, project, environment, number(root, "revision"), flags);
    }

    private static Snapshot.Rule rule(JsonNode flag) {
        String mode = text(flag, "mode");
        return switch (mode) {
            case "OFF", "ON" -> {
                fields(flag, "key", "salt", "mode");
                yield Snapshot.Static.valueOf(mode);
            }
            case "TARGETED" -> {
                fields(flag, "key", "salt", "mode", "subjects", "groups");
                yield new Snapshot.Targeted(ids(flag.get("subjects")), ids(flag.get("groups")));
            }
            case "ROLLOUT" -> {
                fields(flag, "key", "salt", "mode", "assignment", "rollout");
                require(text(flag, "assignment").equals("crc32-ieee-v1"));
                var rollout = flag.get("rollout");
                fields(rollout, "id", "state", "stage", "epoch", "basisPoints");
                String id = text(rollout, "id");
                UUID uuid = UUID.fromString(id);
                require(uuid.toString().equals(id));
                yield new Snapshot.Rollout(uuid, Snapshot.State.valueOf(text(rollout, "state")),
                        Math.toIntExact(number(rollout, "stage")), number(rollout, "epoch"),
                        Math.toIntExact(number(rollout, "basisPoints")));
            }
            default -> throw new IllegalArgumentException("Unsupported flag mode");
        };
    }

    private static List<String> ids(JsonNode array) {
        require(array.isArray());
        var result = new ArrayList<String>();
        for (var item : array) {
            require(item.isString());
            String value = item.asString();
            if (!result.isEmpty()) require(result.getLast().compareTo(value) < 0);
            result.add(value);
        }
        return result;
    }

    private static void fields(JsonNode node, String... names) {
        require(node != null && node.isObject() && Set.of(names).equals(node.propertyNames()));
    }

    private static String text(JsonNode node, String name) {
        require(node.path(name).isString());
        return node.get(name).asString();
    }

    private static long number(JsonNode node, String name) {
        var value = node.path(name);
        require(value.isIntegralNumber() && value.canConvertToLong());
        return value.asLong();
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid snapshot");
    }
}
