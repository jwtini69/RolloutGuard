package dev.delivery.controlplane.rollout;

import dev.delivery.controlplane.HttpFixture;
import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class RolloutCommandsTest extends HttpFixture {
    private static final String START = """
            {"op":"START","flagKey":"report-v2","policy":"guard-v1","reason":"try rollout"}
            """;

    @Test
    void concurrentStartsWithOneKeyPublishOnceAndReturnIdenticalReceipts() throws Exception {
        assertThat(patch(0, "create-001", CREATE).statusCode()).isEqualTo(200);
        var barrier = new CyclicBarrier(100);
        Callable<HttpResponse<String>> start = () -> {
            barrier.await(10, TimeUnit.SECONDS);
            return patch(1, "start-001", START);
        };
        String body;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var responses = pool.invokeAll(Collections.nCopies(100, start));
            body = responses.getFirst().get().body();
            for (var future : responses) {
                var response = future.get();
                assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
                assertThat(response.body()).isEqualTo(body);
            }
        }
        var receipt = json.readTree(body);
        assertThat(receipt.get("op").asString()).isEqualTo("START");
        assertThat(receipt.get("appliedRevision").asLong()).isEqualTo(2);
        var id = UUID.fromString(receipt.get("rolloutId").asString());
        assertThat(db.queryForObject("SELECT id FROM rollouts", UUID.class)).isEqualTo(id);
        assertThat(db.queryForObject("""
                SELECT count(*) FROM rollouts r JOIN flags f USING (env_id, flag_key)
                JOIN environments e ON e.id = r.env_id
                WHERE e.revision=2 AND f.flag_key='report-v2' AND f.mode='ROLLOUT'
                  AND r.policy_version='guard-v1' AND r.state='RUNNING' AND r.stage=0
                  AND r.epoch=1 AND r.next_window=0 AND r.started_by='dev'
                  AND r.epoch_started_at=r.started_at
                """, Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("""
                SELECT id FROM audit_events WHERE operation='START' AND rollout_id=?
                  AND before_rev=1 AND after_rev=2 AND actor='dev' AND reason='try rollout'
                """, Long.class, id)).isEqualTo(receipt.get("auditId").asLong());
        assertThat(db.queryForObject("""
                SELECT response_body = ?::jsonb FROM command_receipts WHERE command_key='start-001'
                """, Boolean.class, body)).isTrue();
        assertPublications(2);
        var snapshot = db.queryForObject("SELECT wire_payload FROM snapshots WHERE revision=2", String.class);
        assertThat(json.readTree(snapshot).get("flags").get(0)).isEqualTo(json.readTree("""
                {"key":"report-v2","salt":"cohort-1","mode":"ROLLOUT","assignment":"crc32-ieee-v1",
                 "rollout":{"id":"%s","state":"RUNNING","stage":0,"epoch":1,"basisPoints":1000}}
                """.formatted(id)));
    }

    @Test
    void rejectsUnsupportedPolicyAndTargetedFlagWithoutPublishing() throws Exception {
        assertThat(patch(0, "create-001", CREATE).statusCode()).isEqualTo(200);
        assertThat(patch(1, "start-001", START.replace("guard-v1", "guard-v2")).statusCode()).isEqualTo(422);
        assertThat(patch(1, "target-001", TARGET).statusCode()).isEqualTo(200);
        assertThat(patch(2, "start-002", START).statusCode()).isEqualTo(409);
        assertThat(db.queryForObject("SELECT mode FROM flags", String.class)).isEqualTo("TARGETED");
        assertThat(db.queryForObject("SELECT count(*) FROM rollouts", Integer.class)).isZero();
        assertPublications(2);
    }

    @Test
    void liveRolloutBlocksAnotherFlagOnlyInItsOwnEnvironment() throws Exception {
        assertThat(patch(0, "create-001", CREATE).statusCode()).isEqualTo(200);
        assertThat(patch(1, "create-002", CREATE.replace("report-v2", "pdf")).statusCode()).isEqualTo(200);
        assertThat(patch(2, "start-001", START).statusCode()).isEqualTo(200);
        assertThat(patch(3, "start-002", START.replace("report-v2", "pdf")).statusCode()).isEqualTo(409);
        assertThat(db.queryForObject("SELECT mode FROM flags WHERE flag_key='pdf'", String.class)).isEqualTo("OFF");
        assertPublications(3);
        assertThat(request("PATCH", "demo-prod/control", "operator-test", CREATE,
                "If-Match", "\"rev-0\"", "Idempotency-Key", "create-001").statusCode()).isEqualTo(200);
        assertThat(request("PATCH", "demo-prod/control", "operator-test", START,
                "If-Match", "\"rev-1\"", "Idempotency-Key", "start-001").statusCode()).isEqualTo(200);
        assertThat(db.queryForList("""
                SELECT e.env_key FROM environments e JOIN rollouts r ON e.id=r.env_id WHERE r.state='RUNNING'
                """, String.class)).containsExactlyInAnyOrder("staging", "demo-prod");
        assertPublications(5);
    }

    private void assertPublications(int expected) {
        assertThat(db.queryForObject("SELECT count(*) FROM snapshots WHERE revision>0", Integer.class)).isEqualTo(expected);
        assertThat(db.queryForObject("SELECT count(*) FROM audit_events", Integer.class)).isEqualTo(expected);
        assertThat(db.queryForObject("SELECT count(*) FROM command_receipts", Integer.class)).isEqualTo(expected);
    }
}
