package com.fams.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.inventory.InventoryNormalReviewRepository.Observation;
import com.fams.inventory.InventorySealSnapshots.ReviewedItem;
import com.fams.inventory.InventorySelectionRepository.RepairLink;
import com.fams.inventory.InventoryTaskRepository.Item;

import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class InventorySealSnapshotsTest {
    private final InventorySealSourceRepository sources = mock(InventorySealSourceRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final InventorySealSnapshots snapshots = new InventorySealSnapshots(sources, json);

    @Test
    void emptyReportHasNoSourceQueries() {
        assertTrue(snapshots.items(List.of(), Map.of(), Map.of(), Map.of()).isEmpty());
        assertTrue(snapshots.evidence(List.of()).isEmpty());
        verifyNoInteractions(sources);
    }

    @Test
    void historyIsGroupedByItemRatherThanThePositionInTheDatabaseResult() {
        var context = new AssetInventoryReviewPort.Context("{}", List.of());
        var reason = new InventoryReadinessRepository.Reason(8, 1, 2, 1, "ASSET_NOT_FOUND", "reason",
                "evidence", 1, 1, "admin", null);
        when(sources.reasonHistory(List.of(9L, 2L))).thenReturn(List.of(reason));
        var rows = snapshots.items(List.of(item(9), item(2)), Map.of(9L, context, 2L, context), Map.of(), Map.of());
        var first = json.readTree(rows.getFirst());
        assertEquals("9", first.path("item").path("id").asText());
        assertTrue(first.path("unobservedHistory").isEmpty());
        var second = json.readTree(rows.getLast());
        assertEquals("8", second.path("unobservedHistory").get(0).path("id").asText());
        assertTrue(second.path("selectionHistory").isArray());
        verify(sources).selectionHistory(List.of(9L, 2L));
        verify(sources).reasonHistory(List.of(9L, 2L));
        verifyNoMoreInteractions(sources);
    }

    @Test
    void twoBatchesKeepOriginalOrderAndDoNotMixEvidenceAcrossObservations() {
        List<Long> ids = LongStream.rangeClosed(1, 201).map(n -> 202 - n).boxed().toList();
        when(sources.repairs(ids.subList(0, 200))).thenReturn(List.of(
                new RepairLink(2, "CONDITION", 1, 41, null),
                new RepairLink(2, "CONDITION", 2, 42, null)));
        when(sources.repairs(List.of(1L))).thenReturn(List.of(new RepairLink(1, "CONDITION", 1, 43, null)));
        var texts = snapshots.evidence(ids.stream().map(this::observation).toList());
        assertEquals(201, texts.size());
        for (int index = 0; index < ids.size(); index++) {
            var row = json.readTree(texts.get(index));
            assertEquals(ids.get(index).toString(), row.path("observation").path("id").asText());
            assertEquals(8, row.size());
            if (ids.get(index) > 2) {
                assertTrue(row.path("repairs").isArray());
                assertTrue(row.path("repairs").isEmpty());
            }
        }
        var repairs = json.readTree(texts.get(199)).path("repairs");
        assertEquals(List.of("41", "42"), repairs.valueStream().map(row -> row.path("repair_id").asText()).toList());
        assertEquals("43", json.readTree(texts.getLast()).path("repairs").get(0).path("repair_id").asText());
        verify(sources, times(2)).subjects(anyList());
        verify(sources, times(2)).decisions(anyList());
        verify(sources, times(2)).transfers(anyList());
        verify(sources, times(2)).repairs(anyList());
        verify(sources, times(2)).dispositions(anyList());
        verify(sources, times(2)).findingLinks(anyList());
        verify(sources, times(2)).recollections(anyList());
        verifyNoMoreInteractions(sources);
    }

    private ReviewedItem item(long id) {
        return new ReviewedItem(new Item(id, 1, id, 1, "{}", null, 1, 1, 1), null);
    }

    private Observation observation(long id) {
        return new Observation(id, 1, "event", 1, null, "device", id, 1, 0, 1L, "scan", "code",
                null, null, null, null, null, null, null, "{}", "hash", "hash", "ACCEPTED", "{}");
    }
}
