package dev.delivery.evaluator;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class CohortTest {
    private int staging(String user) {
        return Cohort.bucket("acme", "research", "staging",
                             "report-v2", "cohort-1", user);
    }

    @Test void stagingVectors() {
        assertEquals(8376, staging("user-001"));
        assertEquals(546, staging("user-002"));
        assertEquals(2180, staging("user-003"));
        assertEquals(6199, staging("user-004"));
    }

    @Test void thresholdIsExclusive() {
        assertFalse(Cohort.selected(0, 0));
        assertTrue(Cohort.selected(999, 1000));
        assertFalse(Cohort.selected(1000, 1000));
        assertTrue(Cohort.selected(9999, 10000));
        assertThrows(IllegalArgumentException.class, () -> Cohort.selected(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> Cohort.selected(10000, 0));
        assertThrows(IllegalArgumentException.class, () -> Cohort.selected(0, -1));
        assertThrows(IllegalArgumentException.class, () -> Cohort.selected(0, 10001));
    }

    @Test void expandingTheReleaseKeepsExistingUsers() {
        assertFalse(Cohort.selected(staging("user-001"), 1000));
        assertTrue(Cohort.selected(staging("user-002"), 1000));
        assertFalse(Cohort.selected(staging("user-003"), 1000));
        assertTrue(Cohort.selected(staging("user-003"), 2500));
        for (int bucket = 0; bucket < 10000; bucket++) {
            if (Cohort.selected(bucket, 1000)) assertTrue(Cohort.selected(bucket, 2500));
            if (Cohort.selected(bucket, 2500)) assertTrue(Cohort.selected(bucket, 5000));
        }
    }
}
