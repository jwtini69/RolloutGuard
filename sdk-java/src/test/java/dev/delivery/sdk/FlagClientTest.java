package dev.delivery.sdk;

import dev.delivery.evaluator.Decision.Reason;
import dev.delivery.evaluator.EvaluationContext;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static dev.delivery.sdk.SnapshotSyncTest.*;
import static org.junit.jupiter.api.Assertions.*;

class FlagClientTest {
    private static final EvaluationContext USER = new EvaluationContext("user-002", List.of());
    private static final String KEY = "report-v2";
    private final AtomicLong clock = new AtomicLong();

    private SnapshotSync sync(SnapshotSync.Fetch fetch) {
        return new SnapshotSync(SCOPE, clock::get, RefreshPolicy.DEFAULT, fetch);
    }

    @Test
    void coldStaleRevokedAndClosedUseCallerDefault() throws Exception {
        var response = new AtomicReference<>(new SnapshotSync.Response(200, TAG, FIXTURE));
        var sync = sync(etag -> response.get());
        var client = new FlagClient(sync);
        try (client) {
            assertFalse(client.awaitReady(Duration.ZERO));
            checkFallback(client, Reason.NOT_READY);
            sync.refresh();
            assertTrue(client.awaitReady(Duration.ZERO));
            var decision = client.booleanDetails(KEY, false, USER);
            assertEquals(546, decision.bucket());
            assertEquals(1, decision.rollout().epoch());
            assertTrue(decision.measurementEligible());
            clock.set(59_999_999_999L);
            assertTrue(client.booleanValue(KEY, false, USER));
            clock.incrementAndGet();
            checkFallback(client, Reason.STALE);
            assertEquals(2L, client.status().revision());
            response.set(new SnapshotSync.Response(304, TAG, ""));
            sync.refresh();
            assertTrue(client.booleanValue(KEY, false, USER));
            response.set(new SnapshotSync.Response(403, null, ""));
            sync.refresh();
            checkFallback(client, Reason.REVOKED);
            assertNull(client.status().revision());
        }
        client.close();
        client.start();
        checkFallback(client, Reason.CLOSED);
    }

    private void checkFallback(FlagClient client, Reason reason) {
        for (boolean fallback : List.of(true, false)) {
            var decision = client.booleanDetails(KEY, fallback, USER);
            assertEquals(reason, decision.reason());
            assertEquals(fallback, decision.value());
            assertEquals(fallback, client.booleanValue(KEY, fallback, USER));
            assertNull(decision.variation());
            assertFalse(decision.measurementEligible());
        }
    }

    @Test
    void noEvaluationIo(@TempDir Path temp) throws Exception {
        var requests = new AtomicInteger();
        var sync = sync(etag -> {
            requests.incrementAndGet();
            return new SnapshotSync.Response(200, TAG, FIXTURE);
        });
        try (var client = new FlagClient(sync); var recording = new Recording()) {
            sync.refresh(); // No polling while measuring the request path.
            assertTrue(client.booleanValue(KEY, false, USER));
            for (String event : List.of("jdk.FileRead", "jdk.FileWrite", "jdk.SocketRead", "jdk.SocketWrite")) {
                recording.enable(event).withThreshold(Duration.ZERO);
            }
            long reader = Thread.currentThread().threadId();
            recording.start();
            int enabled = 0;
            for (int i = 0; i < 100_000; i++) {
                if (client.booleanValue(KEY, false, USER)) enabled++;
            }
            recording.stop();
            assertEquals(100_000, enabled);
            assertEquals(1, requests.get());
            var trace = temp.resolve("evaluation.jfr");
            recording.dump(trace);
            var events = RecordingFile.readAllEvents(trace).stream()
                    .filter(event -> event.getThread() != null && event.getThread().getJavaThreadId() == reader)
                    .toList();
            assertTrue(events.isEmpty(), events::toString);
        }
    }

    @Test
    void concurrentPublicationNeverMixesRevisionRuleOrBucket() throws Exception {
        var revision = new AtomicInteger(1);
        var sync = sync(etag -> {
            int n = revision.incrementAndGet();
            var document = FIXTURE.replace("\"revision\": 2", "\"revision\": " + n)
                    .replace("\"epoch\": 1", "\"epoch\": " + n);
            if (n % 2 != 0) document = document.replace("cohort-1", "cohort-3");
            return new SnapshotSync.Response(200, "\"cfg-" + n + "\"", document);
        });
        try (var client = new FlagClient(sync)) {
            sync.refresh();
            var barrier = new CyclicBarrier(2);
            try (var executor = Executors.newSingleThreadExecutor()) {
                var writer = executor.submit(() -> {
                    for (int i = 0; i < 200; i++) {
                        barrier.await(5, TimeUnit.SECONDS);
                        sync.refresh();
                    }
                    return null;
                });
                for (int i = 0; i < 200; i++) {
                    barrier.await(5, TimeUnit.SECONDS);
                    for (int j = 0; j < 100; j++) {
                        var result = client.booleanDetails(KEY, false, USER);
                        assertEquals(result.revision(), result.rollout().epoch());
                        int expected = result.revision() % 2 == 0 ? 546 : 8047;
                        assertEquals(expected, result.bucket());
                        assertEquals(expected < 1000, result.value());
                    }
                }
                writer.get();
                assertEquals(202L, client.status().revision());
            }
        }
    }

    @Test
    void closeDuringRefreshRejectsLateSuccess() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var worker = new AtomicReference<Thread>();
        var sync = sync(etag -> {
            worker.set(Thread.currentThread());
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                // Simulate a transport that still delivers a response after cancellation.
            }
            return new SnapshotSync.Response(200, TAG, FIXTURE);
        });
        var client = new FlagClient(sync);
        try (client) {
            client.start();
            client.start();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertFalse(client.awaitReady(Duration.ofMillis(1)));
            assertFalse(client.booleanValue(KEY, false, USER));
        } finally {
            release.countDown();
        }
        assertTrue(worker.get().join(Duration.ofSeconds(3)));
        checkFallback(client, Reason.CLOSED);
    }
}
