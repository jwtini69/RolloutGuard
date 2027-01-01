package dev.delivery.controlplane.control;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.delivery.evaluator.EvaluationContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static dev.delivery.controlplane.control.ApiErrors.InvalidRequest;

@RestController
@RequestMapping(Scope.PATH)
class ControlApi {
    private static final Pattern REVISION = Pattern.compile("\"rev-(0|[1-9][0-9]*)\"");
    private final JdbcTemplate db;
    private final JsonMapper json;
    private final CommandService commands;
    private final PreviewService preview;

    ControlApi(JdbcTemplate db, JsonMapper json, CommandService commands, PreviewService preview) {
        this.db = db;
        this.json = json;
        this.commands = commands;
        this.preview = preview;
    }

    @GetMapping("/control")
    ResponseEntity<JsonNode> control(@RequestAttribute Scope scope) {
        // One statement keeps metadata, rollout state and the head at the same database instant.
        var view = db.queryForObject("""
                SELECT jsonb_build_object(
                    'revision', e.revision,
                    'flags', COALESCE((SELECT jsonb_agg(jsonb_build_object(
                        'key', flag_key, 'mode', mode, 'owner', owner_key, 'description', description,
                        'salt', salt, 'audience', audience) ORDER BY flag_key)
                        FROM flags WHERE env_id=e.id), '[]'::jsonb),
                    'activeRollout', (SELECT jsonb_build_object(
                        'id', id, 'flagKey', flag_key, 'stage', stage, 'state', state, 'epoch', epoch)
                        FROM rollouts WHERE env_id=e.id AND state IN ('RUNNING','PAUSED')))
                FROM environments e WHERE tenant_key=? AND project_key=? AND env_key=?
                """, (rs, row) -> json.readTree(rs.getString(1)), scope.tenant(), scope.project(), scope.environment());
        return ResponseEntity.ok().eTag("\"rev-" + view.get("revision").asLong() + "\"").body(view);
    }

    @PatchMapping(path = "/control", consumes = "application/json")
    CommandService.Receipt patch(@RequestAttribute Scope scope, HttpServletRequest request) {
        if (request.getHeader("If-Match") == null) throw new ApiErrors.MissingRevision();
        var match = REVISION.matcher(single(request, "If-Match"));
        String key = single(request, "Idempotency-Key");
        if (!match.matches() || !key.matches("[a-zA-Z0-9._-]{8,100}")) throw new InvalidRequest();
        long expected;
        try {
            expected = Long.parseLong(match.group(1));
        } catch (NumberFormatException ex) {
            throw new InvalidRequest();
        }
        return commands.execute(scope, expected, key, RequestBody.read(request).command());
    }

    private String single(HttpServletRequest request, String name) {
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) throw new InvalidRequest();
        String value = values.nextElement();
        if (values.hasMoreElements()) throw new InvalidRequest();
        return value;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Preview(boolean value, String reason, String variation, Integer bucket, long revision,
                   Long epoch, Integer stage, UUID rolloutId, boolean measurementEligible) {}

    @PostMapping(path = "/preview", consumes = "application/json")
    Preview preview(@RequestAttribute Scope scope, HttpServletRequest request) {
        var body = RequestBody.read(request);
        body.only("flagKey", "targetingKey", "groups", "defaultValue");
        var fallback = body.node().path("defaultValue");
        if (!fallback.isBoolean()) throw new InvalidRequest();
        var context = new EvaluationContext(body.node().has("targetingKey") ? body.text("targetingKey") : null,
                body.node().has("groups") ? body.list("groups") : List.of());
        var result = preview.evaluate(scope, body.text("flagKey"), fallback.asBoolean(), context);
        var rollout = result.rollout();
        return new Preview(result.value(), result.reason().name(), result.variation(), result.bucket(),
                result.revision(), rollout == null ? null : rollout.epoch(), rollout == null ? null : rollout.stage(),
                rollout == null ? null : rollout.id(), result.measurementEligible());
    }
}
