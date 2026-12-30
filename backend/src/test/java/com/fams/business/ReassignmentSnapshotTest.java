package com.fams.business;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ReassignmentSnapshotTest {
    private final ReassignmentSnapshot first = new ReassignmentSnapshot("9007199254740993", 1, "OPEN", 4, -1);
    private final ReassignmentSnapshot second = new ReassignmentSnapshot("2", 1, "OPEN", 4, 0);

    @Test
    void orderIsIrrelevantButEveryLockedItemMustBePresentExactlyOnce() {
        var current = List.of(first, second);
        assertTrue(ReassignmentSnapshot.matches(current, List.of(second, first)));
        assertFalse(ReassignmentSnapshot.matches(current, List.of(first)));
        assertFalse(ReassignmentSnapshot.matches(current, List.of(first, first)));
        assertFalse(ReassignmentSnapshot.matches(current, List.of(second, second)));
        assertFalse(ReassignmentSnapshot.matches(current, List.of(first, second, second)));
    }

    @Test
    void staleStatusOrAnyVersionRejectsTheWholeSubmission() {
        var current = List.of(first, second);
        for (var stale : List.of(
                new ReassignmentSnapshot("2", 2, "OPEN", 4, 0),
                new ReassignmentSnapshot("2", 1, "CLOSED", 4, 0),
                new ReassignmentSnapshot("2", 1, "OPEN", 5, 0),
                new ReassignmentSnapshot("2", 1, "OPEN", 4, -1),
                new ReassignmentSnapshot("3", 1, "OPEN", 4, 0))) {
            assertFalse(ReassignmentSnapshot.matches(current, List.of(first, stale)));
        }
    }
}
