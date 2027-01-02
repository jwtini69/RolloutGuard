package dev.delivery.controlplane.control;

import dev.delivery.controlplane.security.ScopeGrants.Action;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static dev.delivery.controlplane.control.ApiErrors.InvalidRequest;

/** Small, strictly typed JSON objects. Bound the stream even for chunked requests. */
record RequestBody(JsonNode node) {
    private static final int MAX = 16 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    static RequestBody read(HttpServletRequest request) {
        try {
            if (request.getContentLengthLong() > MAX) throw new ApiErrors.TooLarge();
            byte[] bytes = request.getInputStream().readNBytes(MAX + 1);
            if (bytes.length > MAX) throw new ApiErrors.TooLarge();
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
            var node = JSON.readTree(text.toString());
            if (node == null || !node.isObject()) throw new InvalidRequest();
            return new RequestBody(node);
        } catch (IOException | JacksonException ex) {
            throw new InvalidRequest();
        }
    }

    void only(String... names) {
        if (!Set.of(names).containsAll(node.propertyNames())) throw new InvalidRequest();
    }

    String text(String name) {
        var value = node.path(name);
        if (!value.isString() || value.asString().indexOf(0) >= 0) throw new InvalidRequest();
        return value.asString();
    }

    List<String> list(String name) {
        var array = node.path(name);
        if (!array.isArray()) throw new InvalidRequest();
        return array.values().stream().map(item -> {
            if (!item.isString() || item.asString().indexOf(0) >= 0) throw new InvalidRequest();
            return item.asString();
        }).toList();
    }

    Command command() {
        String key = text("flagKey");
        String reason = text("reason");
        if (reason.isBlank() || reason.length() > 240) throw new InvalidRequest();
        String op = text("op");
        return switch (op) {
            case "CREATE" -> {
                only("op", "flagKey", "reason", "owner", "description", "salt");
                yield new Command.Create(key, text("owner"), text("description"), text("salt"), reason);
            }
            case "TARGET" -> {
                only("op", "flagKey", "reason", "subjects", "groups");
                yield new Command.Target(key, list("subjects"), list("groups"), reason);
            }
            case "START" -> {
                only("op", "flagKey", "reason", "policy");
                yield new Command.Start(key, text("policy"), reason);
            }
            case "PAUSE", "RESUME", "ABORT" -> {
                only("op", "flagKey", "reason", "rolloutId");
                String raw = text("rolloutId");
                try {
                    UUID id = UUID.fromString(raw);
                    if (!id.toString().equalsIgnoreCase(raw)) throw new InvalidRequest();
                    yield new Command.ChangeRollout(key, Action.valueOf(op), id, reason);
                } catch (IllegalArgumentException ex) {
                    throw new InvalidRequest();
                }
            }
            case "ENABLE", "DISABLE", "ARCHIVE" -> {
                only("op", "flagKey", "reason");
                yield switch (op) {
                    case "ENABLE" -> new Command.Enable(key, reason);
                    case "DISABLE" -> new Command.Disable(key, reason);
                    default -> new Command.Archive(key, reason);
                };
            }
            default -> throw new InvalidRequest();
        };
    }
}
