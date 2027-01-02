package dev.delivery.controlplane.distribution;

import dev.delivery.controlplane.HttpFixture;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class SnapshotApiTest extends HttpFixture {
    @Test
    void conditionalReadRechecksAuthorizationAndCommittedHead() throws Exception {
        patch(0, "create-001", CREATE);
        patch(1, "target-001", TARGET);
        String path = "staging/snapshot";
        var first = request("GET", path, "reader-test", null);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.headers().firstValue("Cache-Control")).contains("private, no-cache");
        assertThat(first.body()).contains("user-002", "\"revision\":2").doesNotContain("description", "owner");
        var tag = first.headers().firstValue("ETag").orElseThrow();
        assertThat(tag).isEqualTo("\"cfg-2\"");
        var same = request("GET", path, "reader-test", null, "If-None-Match", tag);
        assertThat(same.statusCode()).isEqualTo(304);
        assertThat(same.body()).isEmpty();
        assertThat(request("GET", path, "report-test", null, "If-None-Match", tag).statusCode()).isEqualTo(403);
        assertThat(request("GET", "demo-prod/snapshot", "reader-test", null).statusCode()).isEqualTo(403);
        patch(2, "create-002", CREATE.replace("report-v2", "pdf"));
        var changed = request("GET", path, "reader-test", null, "If-None-Match", tag);
        assertThat(changed.statusCode()).isEqualTo(200);
        assertThat(changed.headers().firstValue("ETag")).contains("\"cfg-3\"");
        assertThat(changed.body()).contains("pdf", "report-v2");
    }

    @Test
    void servesRevisionZeroAndPreservesExactCompilerBytes() throws Exception {
        String path = "staging/snapshot";
        var initial = request("GET", path, "reader-test", null);
        assertThat(initial.headers().firstValue("ETag")).contains("\"cfg-0\"");
        assertThat(initial.body()).contains("\"flags\":[]");
        assertThat(patch(0, "create-001", CREATE).statusCode()).isEqualTo(200);
        var response = request("GET", path, "reader-test", null, "If-None-Match", "\"rev-1\"");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(db.queryForObject(
                "SELECT wire_payload FROM snapshots WHERE revision=1", String.class));
        owner.db().update("UPDATE snapshots SET wire_payload=NULL WHERE revision=1");
        assertThat(request("GET", path, "reader-test", null).body()).isEqualTo(response.body());
    }
}
