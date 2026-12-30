package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class SealLineageTest {
    private static final LocalDateTime TIME = LocalDateTime.of(2026, 1, 1, 0, 0);
    private final InventorySealSourceRepository sources = mock(InventorySealSourceRepository.class);
    private final InventorySelectionRepository selection = mock(InventorySelectionRepository.class);
    private final InventorySealEvidence service = new InventorySealEvidence(sources, selection,
            new ObjectMapper(), mock(InventoryDifferenceService.class));
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final InventoryTaskRepository.Item item = mock(InventoryTaskRepository.Item.class);
    private final InventorySelectionRepository.Review review = mock(InventorySelectionRepository.Review.class);
    private final AssetInventoryReviewPort.Context context = mock(AssetInventoryReviewPort.Context.class);
    private final InventorySelectionRepository.Observation row = mock(InventorySelectionRepository.Observation.class);

    @BeforeEach
    void accepted() {
        when(item.id()).thenReturn(2L);
        when(item.snapshotJson()).thenReturn("{}");
        when(context.snapshotJson()).thenReturn("{}");
        when(review.reviewStatus()).thenReturn("ACCEPTED");
        when(review.observationId()).thenReturn(3L);
        when(review.verifiedObservedAt()).thenReturn(TIME);
        when(review.version()).thenReturn(5L);
        when(row.id()).thenReturn(3L);
        when(row.outcome()).thenReturn("ACCEPTED");
        when(row.calibratedObservedAt()).thenReturn(TIME);
        when(selection.observations(0, 2, 0)).thenReturn(List.of(row));
    }

    @Test
    void missingContextAndDeletedObservationHaveDifferentFailures() {
        assertThatThrownBy(() -> service.validate(task, item, review, null))
                .isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_SEAL_ASSET_UNAVAILABLE");
        when(selection.observations(0, 2, 0)).thenReturn(List.of());
        reject("INVENTORY_SEAL_OBSERVATION_REQUIRED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "selection", "acceptance", "time", "digest", "context"})
    void selectionAndAcceptanceMustReferToTheSameEvidence(String mismatch) {
        String digest = ReflectionTestUtils.invokeMethod(service, "digest", context);
        String bound = "context".equals(mismatch) ? "stale" : digest;
        var accepted = new InventorySealSourceRepository.LineageEvent("acceptance".equals(mismatch) ? 4 : 3,
                "time".equals(mismatch) ? TIME.plusSeconds(1) : TIME, bound);
        when(sources.event(2, 0, 5, "ACCEPTED")).thenReturn(accepted);
        if (!"missing".equals(mismatch)) {
            var selected = new InventorySealSourceRepository.LineageEvent("selection".equals(mismatch) ? 4 : 3,
                    TIME, "digest".equals(mismatch) ? "other" : bound);
            when(sources.event(2, 0, 4, "SELECTED")).thenReturn(selected);
        }
        reject("INVENTORY_SEAL_ACCEPTED_CONTEXT_CHANGED");
    }

    @Test
    void normalAcceptanceRequiresOriginalTimePhysicalSnapshotAndProvenance() {
        reject("INVENTORY_SEAL_NORMAL_LINEAGE_REQUIRED");
        when(row.outcome()).thenReturn("TIME_REVIEW");
        reject("INVENTORY_SEAL_NORMAL_CONTEXT_CHANGED");
        when(row.outcome()).thenReturn("ACCEPTED");
        when(row.calibratedObservedAt()).thenReturn(null, TIME.plusSeconds(1));
        reject("INVENTORY_SEAL_NORMAL_CONTEXT_CHANGED");
        reject("INVENTORY_SEAL_NORMAL_CONTEXT_CHANGED");
        when(row.calibratedObservedAt()).thenReturn(TIME);
        when(context.snapshotJson()).thenReturn("{\"locationId\":5}");
        reject("INVENTORY_SEAL_NORMAL_CONTEXT_CHANGED");
    }

    private void reject(String code) {
        assertThatThrownBy(() -> service.validate(task, item, review, context))
                .isInstanceOf(InventoryFailure.class).hasMessage(code);
    }
}
