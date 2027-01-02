package dev.delivery.controlplane.control;

import dev.delivery.controlplane.PostgresTestConfiguration;
import java.util.List;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.OpaqueTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;

import static dev.delivery.controlplane.control.Command.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {"delivery.bootstrap=true", "delivery.credentials=src/test/resources/grants.json"})
@Import(PostgresTestConfiguration.class)
class CommandServiceTest {
    private static final Scope STAGE = new Scope("acme", "research", "staging");
    private static final Scope PROD = new Scope("acme", "research", "demo-prod");
    private static final String KEY = "report-v2";
    @Autowired CommandService commands;
    @Autowired JdbcTemplate db;
    @Autowired PostgresTestConfiguration.FixtureOwner owner;
    @Autowired OpaqueTokenIntrospector registry;

    private void login(String token) {
        SecurityContextHolder.getContext().setAuthentication(new OpaqueTokenAuthenticationProvider(registry)
                .authenticate(new BearerTokenAuthenticationToken(token)));
    }

    @BeforeEach
    void setup() {
        login("operator-test");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        owner.reset();
    }

    private Create create(String key) {
        return new Create(key, "team", "description", "salt", "test");
    }

    private void checkHistory(int revision) {
        assertThat(db.queryForObject("SELECT sum(revision) FROM environments", Long.class)).isEqualTo((long) revision);
        assertThat(db.queryForObject("SELECT count(*) FROM snapshots", Integer.class)).isEqualTo(3 + revision);
        assertThat(db.queryForObject("SELECT count(*) FROM audit_events", Integer.class)).isEqualTo(revision);
        assertThat(db.queryForObject("SELECT count(*) FROM command_receipts", Integer.class)).isEqualTo(revision);
    }

    @Test
    void runtimeCanAppendAndReplayButCannotRewriteHistory() {
        var first = commands.execute(STAGE, 0, "create-001", create(KEY));
        assertThat(commands.execute(STAGE, 0, "create-001", create(KEY))).isEqualTo(first);
        for (String table : List.of("snapshots", "audit_events", "command_receipts")) {
            for (String sql : List.of("UPDATE " + table + " SET env_id=env_id WHERE false",
                    "DELETE FROM " + table + " WHERE false")) {
                assertThatThrownBy(() -> db.execute(sql)).isInstanceOf(DataAccessException.class)
                        .hasRootCauseInstanceOf(java.sql.SQLException.class)
                        .rootCause().extracting(e -> ((java.sql.SQLException) e).getSQLState()).isEqualTo("42501");
            }
            assertThat(db.queryForObject("SELECT has_table_privilege(current_user, ?, 'TRUNCATE')",
                    Boolean.class, table)).isFalse();
        }
        checkHistory(1);
    }

    @Test
    void rejectsThe101stFlagWithoutPublishingOrSavingTheAttempt() {
        for (int i = 0; i < 100; i++) commands.execute(STAGE, i, "create-00" + i, create("flag-" + i));
        assertThatIllegalArgumentException().isThrownBy(() ->
                commands.execute(STAGE, 100, "create-extra", create("extra")));
        assertThat(db.queryForObject("SELECT count(*) FROM flags", Integer.class)).isEqualTo(100);
        checkHistory(100);
    }

    @Test
    void competingEditsFromRevisionSevenHaveOneWinner() throws Exception {
        for (int i = 0; i < 7; i++) commands.execute(STAGE, i, "command-" + i, create("flag-" + i));
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = pool.invokeAll(List.of(race(barrier, "a"), race(barrier, "b")));
            assertThat(List.of(results.get(0).get(), results.get(1).get()))
                    .containsExactlyInAnyOrder("8", "STALE_REVISION");
        }
        checkHistory(8);
    }

    private Callable<String> race(CyclicBarrier barrier, String key) {
        return () -> {
            login("operator-test");
            barrier.await(10, TimeUnit.SECONDS);
            try {
                return Long.toString(commands.execute(STAGE, 7, "command-" + key, create(key)).appliedRevision());
            } catch (CommandService.Conflict ex) {
                return ex.getMessage();
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
    }

    @Test
    void replayPrecedesHeadCheckButNeverAuthorization() {
        var first = commands.execute(STAGE, 0, "create-001", create(KEY));
        commands.execute(STAGE, 1, "target-001", new Target(KEY, List.of("user-002"), List.of(), "qa"));
        assertThat(commands.execute(STAGE, 0, "create-001", create(KEY))).isEqualTo(first);
        assertThatThrownBy(() -> commands.execute(STAGE, 0, "create-001", create("another")))
                .hasMessage("COMMAND_KEY_REUSED");
        assertThatThrownBy(() -> commands.execute(STAGE, 2, "create-001", create(KEY)))
                .hasMessage("COMMAND_KEY_REUSED");
        login("report-test");
        assertThatThrownBy(() -> commands.execute(STAGE, 0, "create-001", create(KEY)))
                .isInstanceOf(AccessDeniedException.class);
        checkHistory(2);
    }

    @Test
    void auditFailureRollsBackTheWholeChange() {
        owner.db().execute("ALTER TABLE audit_events ADD CONSTRAINT fail_test CHECK (false)");
        try {
            assertThatThrownBy(() -> commands.execute(STAGE, 0, "create-001", create(KEY)))
                    .isInstanceOf(DataAccessException.class);
            checkHistory(0);
            assertThat(db.queryForObject("SELECT count(*) FROM flags", Integer.class)).isZero();
        } finally {
            owner.db().execute("ALTER TABLE audit_events DROP CONSTRAINT fail_test");
        }
    }

    @Test
    void archiveRemovesConfigurationAndReservesKey() {
        commands.execute(STAGE, 0, "create-001", create(KEY));
        commands.execute(STAGE, 1, "enable-001", new Enable(KEY, "try"));
        assertThatIllegalStateException().isThrownBy(() ->
                commands.execute(STAGE, 2, "enable-002", new Enable(KEY, "again")));
        commands.execute(STAGE, 2, "disable-01", new Disable(KEY, "stop"));
        commands.execute(STAGE, 3, "archive-01", new Archive(KEY, "retire"));
        assertThatIllegalStateException().isThrownBy(() -> commands.execute(STAGE, 4, "create-002", create(KEY)));
        assertThat(db.queryForObject("SELECT payload->>'flags' FROM snapshots WHERE revision=4", String.class))
                .isEqualTo("[]");
        checkHistory(4);
    }

    @Test
    void protectedAndForeignScopesCannotBeChanged() {
        commands.execute(PROD, 0, "create-001", create(KEY));
        assertThatThrownBy(() -> commands.execute(PROD, 1, "enable-001", new Enable(KEY, "try")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> commands.execute(PROD, 1, "target-001",
                new Target(KEY, List.of("u"), List.of(), "test"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> commands.execute(new Scope("orbit", "research", "staging"), 0,
                "create-001", create(KEY))).isInstanceOf(AccessDeniedException.class);
        checkHistory(1);
    }

    @Test
    void oversizedPublicationLeavesHeadUnchanged() {
        var users = IntStream.range(0, 50).mapToObj(i -> "x".repeat(125) + i).toList();
        for (int i = 0; i < 41; i++) {
            int rev = 2 * i;
            String key = "flag-" + i;
            commands.execute(STAGE, rev, "create-00" + i, create(key));
            try {
                commands.execute(STAGE, rev + 1, "target-00" + i, new Target(key, users, List.of(), "test"));
            } catch (IllegalArgumentException ex) {
                assertThat(ex).hasMessageContaining("256 KiB");
                checkHistory(rev + 1);
                return;
            }
        }
        fail("Expected snapshot rejection");
    }

    @Test
    void publishesTheWholeScopeWithoutCopyingTargetsIntoAudit() {
        commands.execute(STAGE, 0, "create-001", create(KEY));
        commands.execute(STAGE, 1, "create-002", create("export-pdf"));
        var target = new Target(KEY, List.of("user-002"), List.of("qa"), "test");
        commands.execute(STAGE, 2, "target-001", target);
        assertThat(db.queryForObject("""
                SELECT payload->'flags' = '[
                    {"key":"export-pdf","mode":"OFF","salt":"salt"},
                    {"key":"report-v2","mode":"TARGETED","salt":"salt","subjects":["user-002"],"groups":["qa"]}
                ]'::jsonb FROM snapshots WHERE revision=3
                """, Boolean.class)).isTrue();
        assertThat(db.queryForObject("SELECT details::text FROM audit_events WHERE after_rev=3", String.class))
                .doesNotContain("user-002", "qa");
        assertThatIllegalStateException().isThrownBy(() -> commands.execute(STAGE, 3, "target-002", target));
        checkHistory(3);
    }
}
