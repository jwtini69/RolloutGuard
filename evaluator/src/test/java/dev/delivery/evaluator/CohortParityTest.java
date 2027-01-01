package dev.delivery.evaluator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class CohortParityTest {
    @Test
    void exportStagingBucketsForIndependentVerification() throws IOException {
        int[] thresholds = {1000, 2500, 5000};
        int[] counts = new int[thresholds.length];
        try (var csv = Files.newBufferedWriter(Path.of("target", "cohorts.csv"))) {
            for (int number = 1; number <= 10_000; number++) {
                String subject = String.format(Locale.ROOT, "user-%03d", number);
                int bucket = Cohort.bucket("acme", "research", "staging", "report-v2", "cohort-1", subject);
                csv.write(subject + "," + bucket + "\n");
                for (int i = 0; i < thresholds.length; i++) {
                    if (Cohort.selected(bucket, thresholds[i])) {
                        counts[i]++;
                    }
                }
            }
        }
        assertArrayEquals(new int[]{1007, 2526, 5045}, counts);
    }
}
