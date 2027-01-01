package dev.delivery.evaluator;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static dev.delivery.evaluator.Decision.Reason.*;
import static dev.delivery.evaluator.Snapshot.*;
import static org.junit.jupiter.api.Assertions.*;

class FlagEvaluatorTest {
    private static final String KEY = "report-v2";
    private static final String SALT = "cohort-1";
    private static final EvaluationContext USER = new EvaluationContext("user-002", List.of());

    private Snapshot snapshot(Rule rule) {
        return new Snapshot("acme", "research", "staging", 2, List.of(new Flag(KEY, SALT, rule)));
    }

    @Test
    void missingAndOffAreDifferentEvenWhenBothReturnFalse() {
        var snapshot = snapshot(Static.OFF);
        for (boolean fallback : List.of(false, true)) {
            var missing = FlagEvaluator.evaluate(snapshot, "missing", fallback, USER);
            assertEquals(fallback, missing.value());
            assertEquals(FLAG_NOT_FOUND, missing.reason());
            assertNull(missing.variation());
            var off = FlagEvaluator.evaluate(snapshot, KEY, fallback, USER);
            assertFalse(off.value());
            assertEquals(STATIC, off.reason());
            assertEquals("control", off.variation());
            assertTrue(FlagEvaluator.evaluate(snapshot(Static.ON), KEY, fallback, null).value());
        }
    }

    @Test
    void matchesExactSubjectsOrGroups() {
        var groups = new ArrayList<>(List.of("qa"));
        var rules = snapshot(new Targeted(List.of("user-002"), groups));
        groups.clear();
        assertEquals(TARGET_MATCH, FlagEvaluator.evaluate(rules, KEY, false, USER).reason());
        var member = new EvaluationContext("user-001", List.of("qa"));
        assertTrue(FlagEvaluator.evaluate(rules, KEY, false, member).value());
        var miss = new EvaluationContext("User-002", List.of("QA"));
        var result = FlagEvaluator.evaluate(rules, KEY, true, miss);
        assertFalse(result.value());
        assertEquals(TARGET_MISS, result.reason());
    }

    @Test
    void invalidInputFallsBackWithoutMeasurement() {
        var rules = snapshot(new Targeted(List.of("user-002"), List.of()));
        var missing = new EvaluationContext(null, List.of("qa"));
        assertEquals(TARGETING_KEY_MISSING, FlagEvaluator.evaluate(rules, KEY, true, missing).reason());
        for (var invalid : List.of(new EvaluationContext("bad|key", List.of()),
                new EvaluationContext("x".repeat(129), List.of()),
                new EvaluationContext("user-002", List.of("qa", "qa")),
                new EvaluationContext("user-002", List.of("a b")),
                new EvaluationContext("user-002", List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k")))) {
            var decision = FlagEvaluator.evaluate(rules, KEY, true, invalid);
            assertEquals(INVALID_CONTEXT, decision.reason());
            assertTrue(decision.value());
            assertFalse(decision.measurementEligible());
        }
        assertThrows(IllegalArgumentException.class,
                () -> new Snapshot("a|b", "research", "staging", 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Flag(KEY, "bad|salt", Static.OFF));
    }

    @Test
    void pauseKeepsTheSplitButStopsMeasurement() {
        UUID id = UUID.randomUUID();
        for (var state : State.values()) {
            var rollout = new Rollout(id, state, 0, 1, 1000);
            var snapshot = snapshot(rollout);
            var first = FlagEvaluator.evaluate(snapshot, KEY, false, new EvaluationContext("user-001", List.of()));
            var second = FlagEvaluator.evaluate(snapshot, KEY, false, USER);
            assertFalse(first.value());
            assertEquals(8376, first.bucket());
            assertEquals(546, second.bucket());
            assertTrue(second.value());
            assertEquals("candidate", second.variation());
            for (var decision : List.of(first, second)) {
                assertEquals(SPLIT, decision.reason());
                assertEquals(2, decision.revision());
                assertEquals(rollout, decision.rollout());
                assertEquals(state == State.RUNNING, decision.measurementEligible());
            }
            assertFalse(FlagEvaluator.evaluate(snapshot, KEY, false, null).measurementEligible());
        }
    }

    @Test
    void rejectsInconsistentOrAmbiguousSnapshots() {
        var flag = new Flag(KEY, SALT, Static.OFF);
        assertThrows(IllegalArgumentException.class,
                () -> new Snapshot("acme", "research", "staging", 1, List.of(flag, flag)));
        assertThrows(IllegalArgumentException.class, () -> new Flag("report|v2", SALT, Static.ON));
        assertThrows(IllegalArgumentException.class, () -> new Targeted(List.of(), List.of("qa", "qa")));
        assertThrows(IllegalArgumentException.class, () -> new Rollout(UUID.randomUUID(), State.RUNNING, 0, 1, 2500));
        assertThrows(IllegalArgumentException.class, () -> new Rollout(UUID.randomUUID(), State.RUNNING, 1, 0, 2500));
    }
}
