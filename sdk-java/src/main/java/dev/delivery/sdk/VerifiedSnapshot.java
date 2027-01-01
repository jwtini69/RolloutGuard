package dev.delivery.sdk;

import dev.delivery.evaluator.Snapshot;
import java.time.Duration;

/** Retain the original UTF-8 text to detect a changed representation at the same revision. */
record VerifiedSnapshot(Snapshot snapshot, String etag, String payload, long verifiedAtNanos) {
    private static final long MAX_AGE = Duration.ofSeconds(60).toNanos();

    boolean expired(long now) {
        return now - verifiedAtNanos >= MAX_AGE;
    }

    VerifiedSnapshot renew(long started) {
        return new VerifiedSnapshot(snapshot, etag, payload, started);
    }
}
