package dev.delivery.controlplane.rollout;

import dev.delivery.controlplane.HttpFixture;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

class RolloutLifecycleTest extends HttpFixture {
    private static final String START = """
            {"op":"START","flagKey":"report-v2","policy":"guard-v1","reason":"release"}
            """;
    private static final String DISABLE = """
            {"op":"DISABLE","flagKey":"report-v2","reason":"incident"}
            """;

    @Test
    void pauseKeepsBothArmsAndTheSlotAndResumeRestartsMeasurement() throws Exception {
        UUID id = start();
        assertAssignments(id, 2, 1, true);
        // Model two closed windows without waiting for a controller tick.
        db.update("UPDATE rollouts SET next_window=2 WHERE id=?", id);
        var started = epochStart(id);
        var pause = transition("PAUSE", id);
        var paused = onCall(2, pause);
        assertThat(paused.statusCode()).isEqualTo(200);
        assertAssignments(id, 3, 1, false);
        assertThat(epochStart(id)).isEqualTo(started);
        assertThat(patch(3, "create-other", CREATE.replace("report-v2", "other")).statusCode()).isEqualTo(200);
        assertThat(patch(4, "start-other", START.replace("report-v2", "other")).statusCode()).isEqualTo(409);
        assertThat(onCall(4, transition("RESUME", id)).statusCode()).isEqualTo(403);
        var beforeResume = db.queryForObject("SELECT clock_timestamp()", Timestamp.class);
        assertThat(patch(4, "resume-001", transition("RESUME", id)).statusCode()).isEqualTo(200);
        assertThat(onCall(2, pause).body()).isEqualTo(paused.body());
        assertAssignments(id, 5, 2, true);
        assertThat(epochStart(id)).isAfterOrEqualTo(beforeResume);
        assertThat(db.queryForObject("SELECT next_window FROM rollouts WHERE id=?", Integer.class, id)).isZero();
        assertThat(db.queryForList("SELECT operation FROM audit_events WHERE rollout_id=? ORDER BY after_rev",
                String.class, id)).containsExactly("START", "PAUSE", "RESUME");
    }

    @Test
    void onCallCanAbortPausedAndDisableRunningWithoutTelemetry() throws Exception {
        UUID first = start();
        assertThat(onCall(2, transition("PAUSE", first)).statusCode()).isEqualTo(200);
        assertThat(onCall(3, transition("ABORT", first)).statusCode()).isEqualTo(200);
        assertOff(first, 4, "ABORT");
        UUID second = rolloutId(patch(4, "start-002", START));
        assertThat(second).isNotEqualTo(first);
        assertThat(patch(5, "stale-abort", transition("ABORT", first)).statusCode()).isEqualTo(409);
        assertThat(onCall(5, DISABLE).statusCode()).isEqualTo(200);
        assertOff(second, 6, "DISABLE");
        assertThat(rolloutId(patch(6, "start-003", START))).isNotIn(first, second);
    }

    @Test
    void unrelatedDisablePreservesTheLiveReleaseAndItsWindowCursor() throws Exception {
        UUID id = start();
        db.update("UPDATE rollouts SET next_window=1 WHERE id=?", id);
        var started = epochStart(id);
        assertThat(patch(2, "create-other", CREATE.replace("report-v2", "other")).statusCode()).isEqualTo(200);
        assertThat(patch(3, "target-other", TARGET.replace("report-v2", "other")).statusCode()).isEqualTo(200);
        assertThat(patch(4, "abort-other", transition("ABORT", id).replace("report-v2", "other")).statusCode())
                .isEqualTo(409);
        assertThat(onCall(4, DISABLE.replace("report-v2", "other")).statusCode()).isEqualTo(200);
        assertAssignments(id, 5, 1, true);
        assertThat(epochStart(id)).isEqualTo(started);
        assertThat(db.queryForObject("SELECT next_window FROM rollouts WHERE id=?", Integer.class, id)).isOne();
        var other = snapshot().get("flags").get(0);
        assertThat(other.get("key").asString()).isEqualTo("other");
        assertThat(other.get("mode").asString()).isEqualTo("OFF");
        assertThat(other.has("subjects")).isFalse();
        assertThat(db.queryForObject("SELECT rollout_id FROM audit_events WHERE after_rev=5", UUID.class)).isNull();
    }

    @Test
    void rejectsConflictingTransitionsAndCrossTenantRolloutIds() throws Exception {
        UUID id = start();
        for (String body : List.of(transition("RESUME", id), TARGET, DISABLE.replace("DISABLE", "ENABLE"),
                DISABLE.replace("DISABLE", "ARCHIVE"), transition("PAUSE", UUID.randomUUID()))) {
            assertThat(patch(2, UUID.randomUUID().toString(), body).statusCode()).as(body).isEqualTo(409);
        }
        assertThat(patch(2, "pause-001", transition("PAUSE", id)).statusCode()).isEqualTo(200);
        assertThat(patch(3, "pause-002", transition("PAUSE", id)).statusCode()).isEqualTo(409);
        assertThat(patch(3, "resume-bad", transition("RESUME", UUID.randomUUID())).statusCode()).isEqualTo(409);
        assertThat(request("PATCH", "staging/control", "orbit-test", CREATE,
                "If-Match", "\"rev-0\"", "Idempotency-Key", "create-001").statusCode()).isEqualTo(200);
        assertThat(request("PATCH", "staging/control", "orbit-test", transition("ABORT", id),
                "If-Match", "\"rev-1\"", "Idempotency-Key", "abort-001").statusCode()).isEqualTo(409);
        assertAssignments(id, 3, 1, false);
        assertThat(onCall(3, DISABLE).statusCode()).isEqualTo(200);
        assertOff(id, 4, "DISABLE");
    }

    private UUID start() throws Exception {
        assertThat(patch(0, "create-001", CREATE).statusCode()).isEqualTo(200);
        return rolloutId(patch(1, "start-001", START));
    }

    private UUID rolloutId(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return UUID.fromString(json.readTree(response.body()).get("rolloutId").asString());
    }

    private static String transition(String op, UUID id) {
        return """
                {"op":"%s","flagKey":"report-v2","rolloutId":"%s","reason":"incident"}
                """.formatted(op, id);
    }

    private HttpResponse<String> onCall(int revision, String command) throws Exception {
        return request("PATCH", "staging/control", "oncall-test", command,
                "If-Match", "\"rev-" + revision + "\"", "Idempotency-Key", "on-call-" + revision);
    }

    private Timestamp epochStart(UUID id) {
        return db.queryForObject("SELECT epoch_started_at FROM rollouts WHERE id=?", Timestamp.class, id);
    }

    private JsonNode snapshot() throws Exception {
        var response = request("GET", "staging/snapshot", "reader-test", null);
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body());
    }

    private void assertOff(UUID id, int revision, String op) throws Exception {
        var head = snapshot();
        assertThat(head.get("revision").asInt()).isEqualTo(revision);
        var flag = head.get("flags").get(0);
        assertThat(flag.get("mode").asString()).isEqualTo("OFF");
        assertThat(flag.has("rollout")).isFalse();
        assertThat(db.queryForObject("""
                SELECT count(*) FROM rollouts r JOIN audit_events a ON a.rollout_id=r.id
                WHERE r.id=? AND r.state='ABORTED' AND r.closed_at IS NOT NULL
                  AND a.after_rev=? AND a.operation=? AND a.actor='oncall'
                """, Integer.class, id, revision, op)).isOne();
    }

    private void assertAssignments(UUID id, int revision, int epoch, boolean measuring) throws Exception {
        for (String user : List.of("user-001", "user-002")) {
            var preview = request("POST", "staging/preview", "viewer-test", """
                    {"flagKey":"report-v2","targetingKey":"%s","groups":[],"defaultValue":false}
                    """.formatted(user));
            assertThat(preview.statusCode()).isEqualTo(200);
            var result = json.readTree(preview.body());
            assertThat(result.get("revision").asInt()).isEqualTo(revision);
            assertThat(result.get("rolloutId").asString()).isEqualTo(id.toString());
            assertThat(result.get("stage").asInt()).isZero();
            assertThat(result.get("epoch").asInt()).isEqualTo(epoch);
            assertThat(result.get("measurementEligible").asBoolean()).isEqualTo(measuring);
            boolean candidate = user.equals("user-002");
            assertThat(result.get("bucket").asInt()).isEqualTo(candidate ? 546 : 8376);
            assertThat(result.get("value").asBoolean()).isEqualTo(candidate);
        }
    }
}
