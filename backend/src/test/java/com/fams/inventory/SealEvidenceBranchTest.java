package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class SealEvidenceBranchTest {
    private static final LocalDateTime OBSERVED = LocalDateTime.of(2026, 1, 1, 10, 0);
    private final InventorySealSourceRepository sources = mock(InventorySealSourceRepository.class);
    private final InventorySelectionRepository selection = mock(InventorySelectionRepository.class);
    private final InventorySealEvidence evidence = new InventorySealEvidence(sources, selection,
            new ObjectMapper(), mock(InventoryDifferenceService.class));
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final InventoryTaskRepository.Item item = mock(InventoryTaskRepository.Item.class);
    private final AssetInventoryReviewPort.Context context = mock(AssetInventoryReviewPort.Context.class);
    private final InventorySelectionRepository.Review review = mock(InventorySelectionRepository.Review.class);

    @BeforeEach
    void selected() {
        when(task.id()).thenReturn(1L);
        when(item.id()).thenReturn(2L);
        when(item.snapshotJson()).thenReturn("{}");
        when(context.snapshotJson()).thenReturn("{}");
        when(review.observationId()).thenReturn(3L);
        when(review.version()).thenReturn(2L);
    }

    @Test
    void absentPendingAndUndatedReviewsCannotSeal() {
        assertThatThrownBy(() -> evidence.validate(task, item, null, context))
                .isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_SEAL_REVIEW_REQUIRED");
        when(review.reviewStatus()).thenReturn("PENDING");
        reject("INVENTORY_SEAL_ACCEPTANCE_REQUIRED");
        when(review.reviewStatus()).thenReturn("ACCEPTED");
        reject("INVENTORY_SEAL_ACCEPTANCE_REQUIRED");
    }

    @Test
    void unobservedRequiresReasonAndOnlyExpiredEvidence() {
        when(review.reviewStatus()).thenReturn("NOT_OBSERVED");
        reject("INVENTORY_SEAL_UNOBSERVED_EVIDENCE_CHANGED");
        when(sources.hasUnobservedReason(1, 2, 0)).thenReturn(true);
        observations(observation(3, "EXPIRED"), observation(4, "ACCEPTED"));
        reject("INVENTORY_SEAL_UNOBSERVED_EVIDENCE_CHANGED");
        observations(observation(3, "EXPIRED"));
        assertThatCode(this::validate).doesNotThrowAnyException();
    }

    @Test
    void duplicateCannotBeSelectedButIsIgnoredAlongsideExpiredRows() {
        accepted();
        observations(observation(3, "DUPLICATE"));
        reject("INVENTORY_SEAL_OBSERVATION_INELIGIBLE");
        observations(observation(3, "ACCEPTED"), observation(4, "EXPIRED"), observation(5, "DUPLICATE"));
        assertThatCode(this::validate).doesNotThrowAnyException();
        verify(selection, never()).subjectStates(4L);
        verify(selection, never()).subjectStates(5L);
    }

    @Test
    void competingEvidenceRequiresExplicitDispositionForTheSelectedVersion() {
        accepted();
        observations(observation(3, "ACCEPTED"), observation(4, "CONFLICT_REVIEW"));
        reject("INVENTORY_SEAL_UNDECIDED_EVIDENCE");
        String digest = ReflectionTestUtils.invokeMethod(evidence, "digest", context);
        var event = new InventorySealSourceRepository.LineageEvent(3, OBSERVED, digest);
        when(sources.event(2, 0, 2, "ACCEPTED")).thenReturn(event);
        when(sources.event(2, 0, 1, "SELECTED")).thenReturn(event);
        reject("INVENTORY_SEAL_UNDECIDED_EVIDENCE");
        when(selection.hasCounterDisposition(4L, 3L, 1L)).thenReturn(true);
        assertThatCode(this::validate).doesNotThrowAnyException();
        verify(selection).subjectStates(4L);
    }

    private void accepted() {
        when(review.reviewStatus()).thenReturn("ACCEPTED");
        when(review.verifiedObservedAt()).thenReturn(OBSERVED);
        when(sources.hasNormalAcceptance(3)).thenReturn(true);
    }

    private void observations(InventorySelectionRepository.Observation... rows) {
        when(selection.observations(1, 2, 0)).thenReturn(List.of(rows));
    }

    private InventorySelectionRepository.Observation observation(long id, String outcome) {
        return new InventorySelectionRepository.Observation(id, 2L, 0, OBSERVED, OBSERVED.plusDays(3),
                OBSERVED, OBSERVED, "calibration", OBSERVED, "{}", outcome, "{}");
    }

    private void validate() {
        evidence.validate(task, item, review, context);
    }

    private void reject(String code) {
        assertThatThrownBy(this::validate).isInstanceOf(InventoryFailure.class).hasMessage(code);
    }

    @Test
    void movementAfterObservationBlocksNormalAcceptance() {
        var observation = mock(InventorySelectionRepository.Observation.class);
        when(observation.outcome()).thenReturn("ACCEPTED");
        when(observation.calibratedObservedAt()).thenReturn(OBSERVED);
        when(review.verifiedObservedAt()).thenReturn(OBSERVED);
        when(context.movements()).thenReturn(java.util.Collections.singletonList(null));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(evidence, "normal", item, review, observation, context))
                .hasMessage("INVENTORY_SEAL_NORMAL_CONTEXT_CHANGED");
    }
}
