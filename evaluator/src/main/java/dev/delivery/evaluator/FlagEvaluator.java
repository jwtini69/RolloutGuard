package dev.delivery.evaluator;

import static dev.delivery.evaluator.Decision.Reason.*;
import static dev.delivery.evaluator.Snapshot.*;

public final class FlagEvaluator {
    private FlagEvaluator() {}

    public static Decision evaluate(Snapshot snapshot, String key, boolean fallback, EvaluationContext context) {
        long revision = snapshot.revision();
        Flag flag = snapshot.flags().stream().filter(f -> f.key().equals(key)).findFirst().orElse(null);
        if (flag == null) {
            return new Decision(fallback, FLAG_NOT_FOUND, null, revision, null, null);
        }
        if (flag.rule() instanceof Static mode) {
            return fixed(mode == Static.ON, STATIC, revision);
        }
        if (context == null || context.targetingKey() == null || context.targetingKey().isEmpty()) {
            return new Decision(fallback, TARGETING_KEY_MISSING, null, revision, null, null);
        }
        if (!context.valid()) {
            return new Decision(fallback, INVALID_CONTEXT, null, revision, null, null);
        }
        if (flag.rule() instanceof Targeted targets) {
            boolean match = targets.subjects().contains(context.targetingKey())
                    || context.groups().stream().anyMatch(targets.groups()::contains);
            return fixed(match, match ? TARGET_MATCH : TARGET_MISS, revision);
        }
        var rollout = (Rollout) flag.rule();
        int bucket = Cohort.bucket(snapshot.tenant(), snapshot.project(), snapshot.environment(),
                flag.key(), flag.salt(), context.targetingKey());
        boolean selected = Cohort.selected(bucket, rollout.basisPoints());
        return new Decision(selected, SPLIT, selected ? "candidate" : "control", revision, bucket, rollout);
    }

    private static Decision fixed(boolean value, Decision.Reason reason, long revision) {
        return new Decision(value, reason, value ? "candidate" : "control", revision, null, null);
    }
}
