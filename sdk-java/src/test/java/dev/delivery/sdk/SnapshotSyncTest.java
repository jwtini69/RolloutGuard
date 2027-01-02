package dev.delivery.sdk;

import dev.delivery.wire.SnapshotDecoder;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import dev.delivery.sdk.ClientStatus.State;
import dev.delivery.sdk.ClientStatus.Failure;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static dev.delivery.sdk.SnapshotSync.*;
import static org.junit.jupiter.api.Assertions.*;

class SnapshotSyncTest {
    static final Scope SCOPE = new Scope("acme", "research", "staging");
    static final String TAG = "\"cfg-2\"";
    static final String FIXTURE;

    static {
        try {
            FIXTURE = Files.readString(Path.of("../contracts/staging.json"));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    final AtomicLong clock = new AtomicLong();
    Response next = new Response(200, TAG, FIXTURE);
    String sent;
    long latency;

    private SnapshotSync sync() {
        return new SnapshotSync(SCOPE, clock::get, RefreshPolicy.DEFAULT, etag -> {
            sent = etag;
            clock.addAndGet(latency);
            if (next == null) throw new HttpTimeoutException("timeout");
            return next;
        });
    }

    @Test
    void slowFetchAndFailedRetriesDoNotExtendFreshness() {
        try (var sync = sync()) {
            latency = 2_000_000_000L;
            sync.refresh();
            assertNull(sent);
            assertEquals(0, sync.read().verified().verifiedAtNanos());
            latency = 0;
            clock.set(59_999_000_000L);
            next = null;
            sync.refresh();
            assertEquals(TAG, sent);
            assertEquals(State.DEGRADED, sync.read().state());
            assertEquals(Failure.TIMEOUT, sync.read().failure());
            clock.set(60_000_000_000L);
            assertEquals(State.STALE, sync.read().state());
            next = new Response(304, TAG, "");
            sync.refresh();
            assertEquals(State.FRESH, sync.read().state());
            assertEquals(clock.get(), sync.read().verified().verifiedAtNanos());
        }
    }

    @Test
    void rejectsInvalidRepresentationsWithoutRenewing() {
        try (var sync = sync()) {
            next = new Response(304, TAG, "");
            sync.refresh();
            assertEquals(State.NOT_READY, sync.read().state());
            next = new Response(200, TAG, FIXTURE);
            sync.refresh();
            var saved = sync.read().verified();
            assertNotNull(saved);
            clock.set(1_000_000_000L);
            String newer = FIXTURE.replace("\"revision\": 2", "\"revision\": 3");
            String flag = newer.substring(newer.indexOf('[') + 1, newer.lastIndexOf(']'));
            String second = flag.replace("report-v2", "report-v3").replace("RUNNING", "PAUSED")
                    .replace("783c15400001", "783c15400002");
            String twoLive = newer.replace(flag, flag + "," + second);
            for (String invalid : List.of(twoLive, "{", newer + "{}", newer.replace("acme", "orbit"),
                    newer.replace("research", "other"), newer.replace("staging", "demo-prod"),
                    newer.replace("schemaVersion\": 1", "schemaVersion\": 2"),
                    newer.replace("crc32-ieee-v1", "bad"), newer.replace("1000", "1001"),
                    newer.replace("1000", "\"1000\""), newer.replace("report-v2", "bad|key"),
                    newer.replace("\"epoch\": 1", "\"epoch\": 1, \"epoch\": 2"),
                    newer.replace("\"epoch\": 1", "\"epoch\": 1, \"other\": true"),
                    newer + " ".repeat(262144))) {
                next = new Response(200, "\"cfg-3\"", invalid);
                sync.refresh();
                assertSame(saved, sync.read().verified());
                assertEquals(Failure.INVALID, sync.read().failure());
            }
            for (var invalid : List.of(new Response(200, TAG, FIXTURE + " "),
                    new Response(200, "\"cfg-1\"", FIXTURE.replace("\"revision\": 2", "\"revision\": 1")),
                    new Response(304, "\"cfg-3\"", ""), new Response(200, TAG, newer),
                    new Response(200, null, newer), new Response(503, null, ""))) {
                next = invalid;
                sync.refresh();
                assertSame(saved, sync.read().verified());
            }
            next = new Response(200, "\"cfg-3\"", newer);
            sync.refresh();
            assertEquals(3, sync.read().verified().snapshot().revision());
            assertNull(sync.read().failure());
        }
    }

    @Test
    void revocationRequiresANewClientAndFullFetch() {
        for (int code : List.of(401, 403)) {
            next = new Response(200, TAG, FIXTURE);
            try (var sync = sync()) {
                sync.refresh();
                next = new Response(code, null, "");
                sync.refresh();
                next = new Response(200, TAG, FIXTURE);
                sync.refresh();
                assertEquals(State.REVOKED, sync.read().state());
                assertNull(sync.read().verified());
            }
            try (var replacement = sync()) {
                replacement.refresh();
                assertNull(sent);
                assertEquals(State.FRESH, replacement.read().state());
            }
        }
    }

    @Test
    void defaultDelaysAreBounded() {
        for (int i = 1; i <= 100; i++) {
            long poll = RefreshPolicy.DEFAULT.delayMillis(0);
            assertTrue(poll >= 15000 && poll <= 16000);
            long retry = RefreshPolicy.DEFAULT.delayMillis(i);
            assertTrue(retry > 0 && retry <= 10000);
        }
    }

    @Test
    void coalescesHintsDuringAnInFlightFetch() throws Exception {
        var calls = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        try (var sync = new SnapshotSync(SCOPE, clock::get, RefreshPolicy.DEFAULT, etag -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                release.await(5, TimeUnit.SECONDS);
                return new Response(200, TAG, FIXTURE);
            }
            if (TAG.equals(etag)) done.countDown();
            return new Response(200, "\"cfg-5\"", FIXTURE.replace("\"revision\": 2", "\"revision\": 5"));
        })) {
            sync.start();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            sync.hint(5);
            sync.hint(5);
            sync.hint(3);
            assertEquals(1, calls.get());
            release.countDown();
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(2, calls.get());
        }
    }

    @Test
    void rejectsPartialTargetingAndDuplicateFlagKeys() {
        String prefix = FIXTURE.substring(0, FIXTURE.indexOf('[') + 1);
        String off = "{\"key\":\"report-v2\",\"salt\":\"salt\",\"mode\":\"OFF\"}";
        String target = "{\"key\":\"report-v2\",\"salt\":\"salt\",\"mode\":\"TARGETED\","
                + "\"subjects\":[\"a\",\"b\"],\"groups\":[]}";
        assertEquals(1, SnapshotDecoder.decode(prefix + target + "]}",
                SCOPE.tenant(), SCOPE.project(), SCOPE.environment()).flags().size());
        for (String invalid : List.of(off + "," + off, target.replace("\"b\"", "\"a\""),
                target.replace("\"b\"", "123"), target.replace("TARGETED", "OFF"),
                target.replace("\"a\",\"b\"", "\"b\",\"a\""))) {
            assertThrows(IllegalArgumentException.class, () -> SnapshotDecoder.decode(prefix + invalid + "]}",
                    SCOPE.tenant(), SCOPE.project(), SCOPE.environment()));
        }
    }
}
