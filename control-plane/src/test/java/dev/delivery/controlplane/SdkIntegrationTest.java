package dev.delivery.controlplane;

import dev.delivery.evaluator.Decision;
import dev.delivery.evaluator.EvaluationContext;
import dev.delivery.sdk.ClientStatus;
import dev.delivery.sdk.FlagClient;
import dev.delivery.sdk.RefreshPolicy;
import dev.delivery.sdk.Scope;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class SdkIntegrationTest extends HttpFixture {
    @Test
    void observesCommittedChangesAndStopsServingAfterReaderLosesAccess() throws Exception {
        var endpoint = URI.create("http://127.0.0.1:" + port);
        var scope = new Scope("acme", "research", "staging");
        var credential = new AtomicReference<>("reader-test");
        var policy = new RefreshPolicy(Duration.ofMillis(50), Duration.ZERO, Duration.ofMillis(50));
        var user = new EvaluationContext("user-002", List.of());
        try (var client = new FlagClient(endpoint, scope, credential::get, System::nanoTime, policy)) {
            client.start();
            assertThat(client.awaitReady(Duration.ofSeconds(5))).isTrue();
            assertThat(client.status().revision()).isZero();
            assertThat(patch(0, "create-001", CREATE).statusCode()).isEqualTo(200);
            await().atMost(Duration.ofSeconds(5)).until(() -> client.status().revision() == 1);
            assertThat(client.booleanDetails("report-v2", true, user).reason()).isEqualTo(Decision.Reason.STATIC);
            assertThat(patch(1, "target-001", TARGET).statusCode()).isEqualTo(200);
            await().atMost(Duration.ofSeconds(5)).until(() -> client.booleanValue("report-v2", false, user));
            assertThat(client.status().revision()).isEqualTo(2);
            assertThat(client.status().toString()).doesNotContain("reader-test", "user-002");
            long verified = client.status().lastVerifiedAtNanos();
            await().atMost(Duration.ofSeconds(5)).until(() -> client.status().lastVerifiedAtNanos() > verified);
            credential.set("report-test");
            await().atMost(Duration.ofSeconds(5)).until(() -> client.status().state() == ClientStatus.State.REVOKED);
            var fallback = client.booleanDetails("report-v2", false, user);
            assertThat(fallback.value()).isFalse();
            assertThat(fallback.reason()).isEqualTo(Decision.Reason.REVOKED);
            assertThat(fallback.measurementEligible()).isFalse();
        }
    }
}
