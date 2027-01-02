package dev.delivery.controlplane.control;

import java.util.List;
import java.util.stream.IntStream;
import dev.delivery.controlplane.PostgresTestConfiguration;
import dev.delivery.evaluator.Decision;
import dev.delivery.evaluator.Snapshot;
import dev.delivery.evaluator.FlagEvaluator;
import dev.delivery.evaluator.EvaluationContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = "delivery.bootstrap=true")
@Import(PostgresTestConfiguration.class)
@Transactional
class FlagRulesTest {
    private static final Scope ACME = new Scope("acme", "research", "staging");
    private static final Scope ORBIT = new Scope("orbit", "research", "staging");
    private static final Scope PROD = new Scope("acme", "research", "demo-prod");
    private static final String KEY = "report-v2";
    @Autowired FlagRules rules;
    @Autowired PreviewService preview;
    @Autowired FlagStore drafts;
    @Autowired JdbcTemplate db;

    private void create(Scope scope) {
        rules.create(scope, KEY, "reporting-team", "New generator", "cohort-1");
    }

    private Decision evaluate(Scope scope, String user, String... groups) {
        var draft = new Snapshot(scope.tenant(), scope.project(), scope.environment(), 0, drafts.flags(scope));
        return FlagEvaluator.evaluate(draft, KEY, false, new EvaluationContext(user, List.of(groups)));
    }

    @Test
    void previewRejectsUnexpectedFieldsEvenInLegacyJson() {
        db.update("""
                INSERT INTO snapshots(env_id, revision, payload)
                SELECT env_id, 1, payload || '{"revision":1,"unexpected":true}'::jsonb
                FROM snapshots WHERE revision=0 AND payload->>'tenant'='acme' AND payload->>'environment'='staging'
                """);
        db.update("UPDATE environments SET revision=1 WHERE tenant_key='acme' AND env_key='staging'");
        assertThatIllegalStateException().isThrownBy(() -> preview.evaluate(ACME, KEY, false,
                new EvaluationContext("user-001", List.of())));
    }

    @Test
    void previewUsesOnlyTheRequestedScopeAndDoesNotStoreTheSubject() {
        create(ACME);
        create(ORBIT);
        for (String user : List.of("user-001", "user-002")) {
            assertThat(evaluate(ACME, user).reason()).isEqualTo(Decision.Reason.STATIC);
            assertThat(evaluate(ACME, user).value()).isFalse();
        }
        rules.target(ACME, KEY, List.of("user-002"), List.of("qa"));
        assertThat(preview.evaluate(ACME, KEY, false, new EvaluationContext("user-002", List.of())).reason())
                .isEqualTo(Decision.Reason.FLAG_NOT_FOUND);
        var before = db.queryForList("SELECT * FROM flags ORDER BY env_id");
        assertThat(evaluate(ACME, "user-002").value()).isTrue();
        assertThat(evaluate(ACME, "preview-only", "qa").value()).isTrue();
        assertThat(evaluate(ACME, "user-001").value()).isFalse();
        assertThat(evaluate(ORBIT, "user-002", "qa").value()).isFalse();
        assertThat(evaluate(PROD, "user-002").reason()).isEqualTo(Decision.Reason.FLAG_NOT_FOUND);
        assertThat(db.queryForList("SELECT * FROM flags ORDER BY env_id")).isEqualTo(before);
        rules.target(ACME, KEY, List.of("user-001"), List.of());
        assertThat(evaluate(ACME, "user-002", "qa").value()).isFalse();
    }

    @Test
    void rejectsInvalidAudiencesAndProtectedEnvironments() {
        create(ACME);
        create(PROD);
        var users = IntStream.range(0, 51).mapToObj(i -> "user-" + i).toList();
        assertThatIllegalArgumentException().isThrownBy(() -> rules.target(PROD, KEY, users.subList(0, 1), List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> rules.target(ACME, KEY, users, List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> rules.target(ACME, KEY, List.of(), users.subList(0, 11)));
        assertThatIllegalArgumentException().isThrownBy(() -> rules.target(ACME, KEY, List.of("x", "x"), List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> rules.target(ACME, KEY, List.of(), List.of()));
    }

    @Test
    void cannotReplaceAnExistingSaltOrRenameThroughTargeting() {
        create(ACME);
        assertThatIllegalStateException().isThrownBy(() ->
                rules.create(ACME, KEY, "reporting-team", "Replacement", "new-salt"));
        assertThatIllegalStateException().isThrownBy(() ->
                rules.target(ACME, "report-v3", List.of("user-002"), List.of()));
    }

    @AfterTransaction
    void fixtureDidNotPersist() {
        assertThat(db.queryForObject("SELECT count(*) FROM flags", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM snapshots", Integer.class)).isEqualTo(3);
    }
}
