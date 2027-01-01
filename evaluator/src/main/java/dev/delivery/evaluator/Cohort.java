package dev.delivery.evaluator;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

public final class Cohort {
    private static final int BUCKET_COUNT = 10_000;

    private Cohort() {}

    /** Hash validated fields only. Revision and rollout percentage must never reshuffle users. */
    public static int bucket(String tenant, String project, String environment,
                             String flagKey, String salt, String targetingKey) {
        String input = String.join("|", tenant, project, environment, flagKey, salt, targetingKey);
        CRC32 crc = new CRC32();
        crc.update(input.getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % BUCKET_COUNT);
    }

    public static boolean selected(int bucket, int basisPoints) {
        if (bucket < 0 || bucket >= BUCKET_COUNT) {
            throw new IllegalArgumentException("Bucket must be between 0 and 9999");
        }
        if (basisPoints < 0 || basisPoints > BUCKET_COUNT) {
            throw new IllegalArgumentException("Threshold must be between 0 and 10000 basis points");
        }
        return bucket < basisPoints;
    }
}
