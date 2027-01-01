package dev.delivery.sdk;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/** Poll cadence and retry timing. The 60-second safety limit is independent of scheduling. */
public record RefreshPolicy(Duration pollInterval, Duration jitter, Duration initialRetry) {
    public static final RefreshPolicy DEFAULT = new RefreshPolicy(
            Duration.ofSeconds(15), Duration.ofSeconds(1), Duration.ofSeconds(1));

    public RefreshPolicy {
        if (pollInterval.toMillis() < 1 || pollInterval.compareTo(Duration.ofSeconds(60)) > 0
                || jitter.isNegative() || jitter.compareTo(Duration.ofSeconds(1)) > 0
                || initialRetry.toMillis() < 1 || initialRetry.compareTo(Duration.ofSeconds(10)) > 0) {
            throw new IllegalArgumentException("Invalid refresh timing");
        }
    }

    long delayMillis(int failures) {
        var random = ThreadLocalRandom.current();
        if (failures == 0) return pollInterval.toMillis() + random.nextLong(jitter.toMillis() + 1);
        long cap = Math.min(10_000, initialRetry.toMillis() << Math.min(14, failures - 1));
        return random.nextLong(Math.max(1, cap / 2), cap + 1);
    }
}
