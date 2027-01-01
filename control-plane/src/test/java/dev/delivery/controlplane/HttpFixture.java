package dev.delivery.controlplane;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"delivery.bootstrap=true", "delivery.credentials=src/test/resources/grants.json"})
@Import(PostgresTestConfiguration.class)
public abstract class HttpFixture {
    @LocalServerPort int port;
    @Autowired protected JdbcTemplate db;
    @Autowired protected JsonMapper json;
    private final HttpClient client = HttpClient.newHttpClient();

    protected static final String CREATE = """
            {"op":"CREATE","flagKey":"report-v2","owner":"team","description":"Reports","salt":"cohort-1","reason":"try"}
            """;
    protected static final String TARGET = """
            {"op":"TARGET","flagKey":"report-v2","subjects":["user-002"],"groups":[],"reason":"test"}
            """;

    protected HttpResponse<String> request(String method, String path, String token, String body, String... headers)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/v1/projects/research/environments/" + path))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + token)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) request.header("Content-Type", "application/json");
        if (headers.length > 0) request.headers(headers);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> patch(int rev, String key, String body) throws Exception {
        return request("PATCH", "staging/control", "stage-test", body,
                "If-Match", "\"rev-" + rev + "\"", "Idempotency-Key", key);
    }

    @AfterEach
    void resetFixture() {
        client.close();
        db.execute("TRUNCATE audit_events, command_receipts, flags, rollouts");
        db.update("DELETE FROM snapshots WHERE revision>0");
        db.update("UPDATE environments SET revision=0");
    }
}
