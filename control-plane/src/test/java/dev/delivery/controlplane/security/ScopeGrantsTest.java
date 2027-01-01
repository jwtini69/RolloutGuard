package dev.delivery.controlplane.security;

import dev.delivery.controlplane.PostgresTestConfiguration;
import dev.delivery.controlplane.control.Scope;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import tools.jackson.databind.json.JsonMapper;

import static dev.delivery.controlplane.security.ScopeGrants.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "delivery.credentials=src/test/resources/grants.json")
@Import(PostgresTestConfiguration.class)
class ScopeGrantsTest {
    @LocalServerPort int port;

    private int get(String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/v1/projects/research/environments/" + path));
        if (token != null) request.header("Authorization", "Bearer " + token);
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    @Test
    void checksAuthenticationAndScopeBeforeRouting() throws Exception {
        assertThat(get("staging/control", null)).isEqualTo(401);
        assertThat(get("staging/control", "revoked")).isEqualTo(401);
        assertThat(get("demo-prod/control", "stage-test")).isEqualTo(403);
        assertThat(get("INVALID/control", "stage-test")).isEqualTo(403);
        assertThat(get("staging/control", "report-test")).isEqualTo(403);
        assertThat(get("demo-prod/stream", "reader-test")).isEqualTo(403);
        assertThat(get("staging/control?tenant=orbit", "stage-test")).isEqualTo(403);
        // Task 10 will replace the authorized request's missing handler with GET control.
        assertThat(get("staging/control", "stage-test")).isEqualTo(404);
    }

    @Test
    void onCallCannotResumeOrCrossTenants() {
        var actor = new ScopeGrants("alice", "acme", List.of(new Grant("research", "staging", Role.ON_CALL)));
        var scope = new Scope("acme", "research", "staging");
        assertThat(actor.allows(scope, Action.PAUSE)).isTrue();
        assertThat(actor.allows(scope, Action.ABORT)).isTrue();
        assertThat(actor.allows(scope, Action.RESUME)).isFalse();
        assertThat(actor.allows(new Scope("orbit", "research", "staging"), Action.DISABLE)).isFalse();
    }

    @Test
    void roleMatrixSeparatesOperatorsReadersAndReporters() {
        var scope = new Scope("acme", "research", "staging");
        for (var role : Role.values()) {
            var actor = new ScopeGrants("alice", "acme", List.of(new Grant("research", "staging", role)));
            for (var action : Action.values()) {
                boolean allowed = switch (action) {
                    case SNAPSHOT -> role == Role.SDK_READER;
                    case REPORT -> role == Role.REPORTER;
                    case READ -> role != Role.SDK_READER && role != Role.REPORTER;
                    case PAUSE, ABORT, DISABLE -> role == Role.ON_CALL || role == Role.DEVELOPER
                            || role == Role.RELEASE_OPERATOR;
                    default -> role == Role.DEVELOPER || role == Role.RELEASE_OPERATOR;
                };
                assertThat(actor.allows(scope, action)).as("%s %s", role, action).isEqualTo(allowed);
            }
        }
    }

    @Test
    void removalRevokesCredentialOnNextAuthentication(@TempDir Path dir)
            throws Exception {
        var path = Files.copy(Path.of("src/test/resources/grants.json"), dir.resolve("grants"));
        var registry = new SecurityConfig().credentials(path.toString(), JsonMapper.builder().build());
        assertThat(registry.introspect("stage-test").getName()).isEqualTo("dev");
        Files.writeString(path, "{}");
        assertThatThrownBy(() -> registry.introspect("stage-test"))
                .isInstanceOf(BadOpaqueTokenException.class);
    }

    @Test
    void overloadedIngestionDoesNotBlockOperators() throws Exception {
        var filter = new ObservationLimit(1);
        String base = "/v1/projects/research/environments/staging/";
        var busy = new MockHttpServletResponse();
        var operator = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", base + "observations"),
                new MockHttpServletResponse(), (request, response) -> {
            filter.doFilter(new MockHttpServletRequest("POST", base + "observations"),
                    busy, (req, res) -> fail("No observation capacity"));
            filter.doFilter(new MockHttpServletRequest("PATCH", base + "control"),
                    operator, (req, res) -> operator.setStatus(204));
        });
        assertThat(busy.getStatus()).isEqualTo(429);
        assertThat(operator.getStatus()).isEqualTo(204);
    }
}
