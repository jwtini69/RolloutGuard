package dev.delivery.controlplane.control;

import dev.delivery.controlplane.HttpFixture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ControlApiTest extends HttpFixture {
    private static final String PREVIEW = """
            {"flagKey":"report-v2","targetingKey":"user-002","groups":[],"defaultValue":false}
            """;

    @Test
    void lifecycleWithReadOnlyPreviewAndReplay() throws Exception {
        var first = patch(0, "create-001", CREATE);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(json.readTree(first.body()).get("appliedRevision").asLong()).isEqualTo(1);
        assertThat(patch(1, "target-001", TARGET).statusCode()).isEqualTo(200);
        var preview = request("POST", "staging/preview", "viewer-test", PREVIEW);
        assertThat(preview.statusCode()).isEqualTo(200);
        assertThat(preview.body()).contains("TARGET_MATCH", "\"revision\":2", "\"value\":true");
        assertThat(patch(0, "create-001", CREATE).body()).isEqualTo(first.body());
        var head = request("GET", "staging/control", "viewer-test", null);
        assertThat(head.headers().firstValue("ETag")).contains("\"rev-2\"");
        assertThat(head.body()).contains("team", "Reports", "TARGETED");
        var audit = request("GET", "staging/audit", "stage-test", null);
        assertThat(audit.statusCode()).isEqualTo(200);
        assertThat(audit.body()).doesNotContain("user-002", "stage-test");
        assertThat(json.readTree(audit.body()).get("events").size()).isEqualTo(2);
        int rev = 2;
        for (var op : List.of("ENABLE", "DISABLE", "ARCHIVE")) {
            var command = "{\"op\":\"" + op + "\",\"flagKey\":\"report-v2\",\"reason\":\"test\"}";
            assertThat(patch(rev++, "command-" + op, command).statusCode()).isEqualTo(200);
        }
        assertThat(patch(5, "create-002", CREATE).statusCode()).isEqualTo(409);
    }

    @Test
    void rejectsMalformedAndStaleWrites() throws Exception {
        assertThat(request("PATCH", "staging/control", "stage-test", CREATE,
                "Idempotency-Key", "create-001").statusCode()).isEqualTo(428);
        for (String tag : List.of("*", "W/\"rev-0\"", "\"rev-0\", \"rev-1\"", "\"cfg-0\"")) {
            assertThat(request("PATCH", "staging/control", "stage-test", CREATE,
                    "If-Match", tag, "Idempotency-Key", "create-001").statusCode()).isEqualTo(400);
        }
        for (String bad : List.of("{", CREATE + CREATE, CREATE.replace("{", "{\"tenant\":\"orbit\","),
                CREATE.replace("{", "{\"op\":\"CREATE\","), CREATE.replace("\"team\"", "5"))) {
            assertThat(patch(0, "create-001", bad).statusCode()).as(bad).isEqualTo(400);
        }
        assertThat(patch(0, "create-001", " ".repeat(16385)).statusCode()).isEqualTo(413);
        assertThat(patch(0, "create-001", CREATE.replace("cohort-1", "bad|salt")).statusCode()).isEqualTo(422);
        assertThat(patch(0, "create-001", CREATE).statusCode()).isEqualTo(200);
        assertThat(patch(0, "create-001", TARGET).statusCode()).isEqualTo(409);
        var stale = patch(0, "target-001", TARGET);
        assertThat(stale.statusCode()).isEqualTo(412);
        assertThat(stale.body()).contains("STALE_REVISION", "\"currentRevision\":1", "requestId");
    }

    @Test
    void protectsWritesAndBindsAuditPages() throws Exception {
        assertThat(request("PATCH", "staging/control", "viewer-test", CREATE, "If-Match", "\"rev-0\"",
                "Idempotency-Key", "create-001").statusCode()).isEqualTo(403);
        assertThat(request("POST", "demo-prod/preview", "stage-test", PREVIEW).statusCode()).isEqualTo(403);
        assertThat(patch(0, "create-001", CREATE).statusCode()).isEqualTo(200);
        assertThat(patch(1, "target-001", TARGET).statusCode()).isEqualTo(200);
        var page = request("GET", "staging/audit?limit=1", "stage-test", null);
        assertThat(page.body()).contains("TARGET").doesNotContain("CREATE");
        String path = "staging/audit?cursor=" + json.readTree(page.body()).get("nextCursor").asString();
        assertThat(request("GET", path, "stage-test", null).body()).contains("CREATE").doesNotContain("TARGET");
        assertThat(request("GET", path, "orbit-test", null).statusCode()).isEqualTo(400);
        assertThat(request("GET", path + "&flagKey=report-v2", "stage-test", null).statusCode()).isEqualTo(400);
        assertThat(request("GET", "staging/audit?limit=101", "stage-test", null).statusCode()).isEqualTo(400);
        assertThat(request("GET", "staging/control", "orbit-test", null).body()).doesNotContain("report-v2");
    }

    @Test
    void onlyOneConcurrentWriterCanMoveTheHead() throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return patch(0, "create-001", CREATE).statusCode();
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return patch(0, "create-002", CREATE.replace("report-v2", "pdf")).statusCode();
            });
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 412);
        }
        assertThat(db.queryForObject("SELECT count(*) FROM audit_events", Integer.class)).isEqualTo(1);
    }

    @Test
    void rejectsInvalidHeadersAndCursorsAndProtectsProduction() throws Exception {
        assertThat(request("PATCH", "staging/control", "stage-test", CREATE,
                "If-Match", "\"rev-0\"", "If-Match", "\"rev-0\"", "Idempotency-Key", "create-001")
                .statusCode()).isEqualTo(400);
        assertThat(patch(0, "short", CREATE).statusCode()).isEqualTo(400);
        assertThat(request("GET", "staging/audit?cursor=invalid", "stage-test", null).statusCode()).isEqualTo(400);
        assertThat(request("PATCH", "demo-prod/control", "operator-test", TARGET,
                "If-Match", "\"rev-0\"", "Idempotency-Key", "target-001").statusCode()).isEqualTo(403);
        assertThat(request("GET", "staging/control", "reader-test", null).statusCode()).isEqualTo(403);
    }

    @Test
    void rolloutCommandsRequireExactFieldsAndCanonicalIds() throws Exception {
        String start = """
                {"op":"START","flagKey":"report-v2","policy":"guard-v1","reason":"try"}
                """;
        String pause = """
                {"op":"PAUSE","flagKey":"report-v2","rolloutId":"9e623368-ce81-4cb5-86c9-783c15400001","reason":"try"}
                """;
        for (String bad : List.of(start.replace("policy", "rolloutId"), pause.replace("9e623368", "1"),
                pause.replace("PAUSE", "DISABLE"), pause.replace("rolloutId", "policy"))) {
            assertThat(patch(0, "bad-fields", bad).statusCode()).isEqualTo(400);
        }
        assertThat(patch(0, "bad-policy", start.replace("guard-v1", "unknown")).body())
                .contains("INVALID_POLICY");
        assertThat(patch(0, "no-release", pause).statusCode()).isEqualTo(409);
    }
}
