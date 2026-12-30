package com.fams.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class SubjectHistoryContractTest {
    @Test
    void bothRowsFreezeHistoryButOnlyDifferencesContainAClientEvent() {
        var entries = new ArrayList<SelectionViews.RepairLinkRow>();
        var evidence = new SelectionViews.EvidenceSubjectRow("1", "CONDITION", "2", "3", 0, "OPEN",
                null, null, null, null, null, null, 1, null, List.of(), entries);
        var difference = new SelectionViews.DifferenceSubjectRow("1", "CONDITION", "2", "3", 0, "OPEN",
                null, null, null, null, null, null, 1, "event-1", null, List.of(), entries);
        entries.add(new SelectionViews.RepairLinkRow("1", "CONDITION", 1, "9", null));
        assertTrue(evidence.repairLinks().isEmpty());
        assertTrue(difference.repairLinks().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> evidence.repairLinks().add(entries.getFirst()));
        assertThrows(UnsupportedOperationException.class, () -> difference.repairLinks().add(entries.getFirst()));

        var json = new ObjectMapper();
        var first = json.valueToTree(evidence);
        var second = json.valueToTree(difference);
        assertFalse(first.has("client_event_id"));
        assertEquals("event-1", second.path("client_event_id").asText());
        for (var row : List.of(first, second)) {
            assertTrue(row.path("decisions").isNull());
            assertTrue(row.path("links").isArray());
            assertTrue(row.path("repairLinks").isArray());
        }
    }
}
