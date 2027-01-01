package dev.delivery.evaluator;

public record Decision(boolean value, Reason reason, String variation, long revision,
                       Integer bucket, Snapshot.Rollout rollout) {
    public enum Reason {
        STATIC, TARGET_MATCH, TARGET_MISS, SPLIT, FLAG_NOT_FOUND, TARGETING_KEY_MISSING, INVALID_CONTEXT,
        NOT_READY, STALE, REVOKED, CLOSED
    }

    public boolean measurementEligible() {
        return rollout != null && rollout.state() == Snapshot.State.RUNNING;
    }
}
