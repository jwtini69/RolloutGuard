package dev.delivery.sdk;

import dev.delivery.wire.SnapshotDecoder;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static dev.delivery.sdk.SnapshotSyncTest.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpSnapshotTest {
    @Test
    void backgroundPollSendsCredentialsAndRevalidates() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var conditional = new CountDownLatch(1);
        var calls = new AtomicInteger();
        server.createContext("/v1/projects/research/environments/staging/snapshot", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                if (!"Bearer sdk-test".equals(headers.getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                exchange.getResponseHeaders().add("ETag", TAG);
                if (calls.incrementAndGet() == 1) {
                    var body = FIXTURE.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } else if (TAG.equals(headers.getFirst("If-None-Match"))) {
                    exchange.sendResponseHeaders(304, -1);
                    conditional.countDown();
                } else {
                    exchange.sendResponseHeaders(500, -1);
                }
            }
        });
        server.start();
        var origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var policy = new RefreshPolicy(Duration.ofMillis(20), Duration.ZERO, Duration.ofMillis(10));
        try (var client = new FlagClient(origin, SCOPE, () -> "sdk-test", System::nanoTime, policy)) {
            client.start();
            assertTrue(client.awaitReady(Duration.ofSeconds(5)), () -> client.status().toString());
            assertTrue(conditional.await(5, TimeUnit.SECONDS));
            assertEquals(2L, client.status().revision());
            assertFalse(client.status().toString().contains("sdk-test"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void boundsChunkedBodiesAndRejectsInvalidUtf8() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var body = new AtomicReference<>(new byte[SnapshotDecoder.MAX_BYTES + 1]);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().add("ETag", TAG);
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(body.get());
            }
        });
        server.start();
        var origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        try (var transport = new SnapshotHttp(origin, SCOPE, () -> "sdk-test")) {
            assertEquals("", transport.get(null).payload());
            body.set(new byte[]{(byte) 0xff});
            assertEquals("", transport.get(null).payload());
            body.set(FIXTURE.getBytes(StandardCharsets.UTF_8));
            assertEquals(FIXTURE, transport.get(null).payload());
        } finally {
            server.stop(0);
        }
    }
}
