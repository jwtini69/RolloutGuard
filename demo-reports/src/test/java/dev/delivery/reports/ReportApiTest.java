package dev.delivery.reports;

import com.sun.net.httpserver.HttpServer;
import dev.delivery.sdk.FlagClient;
import dev.delivery.sdk.RefreshPolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.json.JsonMapper;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

class ReportApiTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final AtomicInteger revision = new AtomicInteger(1);

    @TestConfiguration
    static class FastPoll {
        @Bean @Primary
        RefreshPolicy fastPolicy() {
            return new RefreshPolicy(Duration.ofMillis(50), Duration.ZERO, Duration.ofMillis(20));
        }
    }

    @Test
    void defaultProfileServesOnlyKnownFixturesWithoutDiagnosticsOrFaultControls() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        try (var app = start(server, "default"); var http = HttpClient.newHttpClient()) {
            var response = post(http, app, "/demo/reports", "cloud-01");
            assertAll(
                    () -> assertEquals(200, response.statusCode()),
                    () -> assertEquals(JSON.readTree("""
                            {"generator":"v1","fixtureId":"cloud-01","report":{"services":3,"monthlyCostCents":12500}}
                            """), JSON.readTree(response.body())),
                    () -> assertEquals(400, post(http, app, "/demo/reports", "unknown").statusCode()),
                    () -> assertEquals(404, post(http, app, "/demo/faults", "cloud-01").statusCode()));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void bothInstancesSwitchWithoutRestartingAndPreserveCloudFacts() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/projects/research/environments/staging/snapshot", exchange -> {
            try (exchange) {
                if (!"Bearer synthetic-reader".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                int rev = revision.get();
                var body = """
                        {"schemaVersion":1,"tenant":"acme","project":"research","environment":"staging",
                         "revision":%d,"flags":[{"key":"report-v2","salt":"cohort-1","mode":"%s"}]}
                        """.formatted(rev, rev == 2 ? "ON" : "OFF").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("ETag", "\"cfg-" + rev + "\"");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (var first = start(server, "demo"); var second = start(server, "demo");
             var http = HttpClient.newHttpClient()) {
            assertReport(http, first, "v1", 1);
            assertReport(http, second, "v1", 1);
            revision.set(2);
            assertReport(http, first, "v2", 2);
            assertReport(http, second, "v2", 2);
            verifyInFlightRequest(first);
            assertReport(http, first, "v1", 3);
            assertReport(http, second, "v1", 3);
        } finally {
            server.stop(0);
        }
    }

    private void verifyInFlightRequest(ConfigurableApplicationContext app) throws Exception {
        var flags = app.getBean(FlagClient.class);
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var generators = new Generators(JSON) {
            @Override
            Report v1() {
                throw new AssertionError("A candidate request must only run v2");
            }

            @Override
            Report v2() {
                entered.countDown();
                try {
                    assertTrue(resume.await(15, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return super.v2();
            }
        };
        var api = new ReportApi(flags, generators, app.getEnvironment());
        try (var worker = Executors.newSingleThreadExecutor()) {
            var result = worker.submit(() -> api.create(new ReportApi.Input("user-002", "cloud-01")));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                revision.set(3);
                await().until(() -> Long.valueOf(3).equals(flags.status().revision()));
            } finally {
                resume.countDown();
            }
            var completed = result.get(5, TimeUnit.SECONDS);
            assertEquals("v2", completed.generator());
            assertEquals(2L, completed.revision());
        }
    }

    private ConfigurableApplicationContext start(HttpServer server, String profile) {
        return new SpringApplicationBuilder(ReportsApplication.class, FastPoll.class)
                .run("--server.port=0", "--spring.profiles.active=" + profile,
                        "--delivery.reader-token=synthetic-reader",
                        "--delivery.endpoint=http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void assertReport(HttpClient http, ConfigurableApplicationContext app, String generator,
                              long revision) throws Exception {
        await().until(() -> Long.valueOf(revision).equals(app.getBean(FlagClient.class).status().revision()));
        var response = post(http, app, "/demo/reports", "cloud-01");
        assertEquals(200, response.statusCode());
        assertEquals(JSON.readTree("""
                {"generator":"%s","fixtureId":"cloud-01","report":{"services":3,"monthlyCostCents":12500},
                 "reason":"STATIC","revision":%d}
                """.formatted(generator, revision)), JSON.readTree(response.body()));
    }

    private HttpResponse<String> post(HttpClient http, ConfigurableApplicationContext app,
                                      String path, String fixture) throws Exception {
        var port = app.getEnvironment().getRequiredProperty("local.server.port");
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"subject":"user-002","fixtureId":"%s"}
                        """.formatted(fixture))).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
