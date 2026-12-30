package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class SelectionDimensionGuardTest {
    private final InventorySelectionRepository selection = mock(InventorySelectionRepository.class);
    private final InventoryDifferenceService differences = mock(InventoryDifferenceService.class);
    private final InventorySelectionService service = new InventorySelectionService(mock(JdbcTemplate.class), null,
            selection, new ObjectMapper(), null, null, Clock.systemUTC(), differences);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final InventorySelectionRepository.Observation observation = mock(InventorySelectionRepository.Observation.class);

    @BeforeEach
    void published() {
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        when(task.publishedAt()).thenReturn(LocalDateTime.of(2026, 1, 1, 0, 0));
    }

    @Test
    void missingPreparationDuplicateOrWrongDimensionAreDifferentFailures() {
        var time = new InventoryEvidenceInput.Reference("TIME", 0);
        assertThatThrownBy(() -> checked(false, time, time)).hasMessage("INVENTORY_REVIEW_SUBJECT_DUPLICATE");
        when(differences.requiredDimensions(anyLong(), any(), any())).thenReturn(Set.of("TIME"));
        assertThatThrownBy(() -> checked(false, time)).hasMessage("INVENTORY_REVIEW_PREPARATION_REQUIRED");
        when(selection.subjects(1, true)).thenReturn(List.of(subject("TIME", "OPEN")));
        assertThatThrownBy(() -> checked(false, new InventoryEvidenceInput.Reference("LOCATION", 0)))
                .hasMessage("INVENTORY_REVIEW_ALL_DIMENSIONS_REQUIRED");
        assertThat(checked(false, time)).hasSize(1);
    }

    @Test
    void chosenEvidenceRequiresAtLeastOneUnresolvedSpecialDimension() {
        var location = subject("LOCATION", "OPEN");
        when(selection.subjects(1, true)).thenReturn(List.of(location));
        assertThatThrownBy(() -> checked(true)).hasMessage("INVENTORY_REVIEW_NO_SPECIAL_DIMENSIONS");
        var time = new InventoryEvidenceInput.Reference("TIME", 0);
        when(selection.subjects(1, true)).thenReturn(List.of(location, subject("TIME", "TRANSFERRED")));
        assertThatThrownBy(() -> checked(true, time)).hasMessage("INVENTORY_REVIEW_EVIDENCE_ALREADY_DECIDED");
        var pending = subject("TIME", "OPEN");
        when(selection.subjects(1, true)).thenReturn(List.of(location, pending));
        assertThat(checked(true, time)).containsExactly(pending);
    }

    private InventorySelectionRepository.Subject subject(String dimension, String status) {
        return new InventorySelectionRepository.Subject(1, dimension, 2, 3L, 0, status,
                null, null, null, null, null, null, 0);
    }

    private List<InventorySelectionRepository.Subject> checked(boolean chosen, InventoryEvidenceInput.Reference... refs) {
        var input = new InventoryEvidenceInput.Decision(1, 0, 1, 0, "a".repeat(64), "NOTE",
                List.of(refs), "已核对", "已核对所有待复核的维度");
        return ReflectionTestUtils.invokeMethod(service, "checkedSubjects", actor, current, task, observation, input, chosen);
    }

    @Test
    void closedSelectionUsesRecordedReviewerAndDispositionMethod() {
        var closed = new InventorySelectionRepository.Subject(1, "TIME", 2, 3L, 0, "CLOSED",
                "NOTE", null, null, 4L, "reviewer", LocalDateTime.of(2026, 1, 1, 0, 0), 0);
        when(selection.subjects(1, true)).thenReturn(List.of(closed));
        var conflict = assertThrows(InventoryReviewConflict.class,
                () -> checked(true, new InventoryEvidenceInput.Reference("TIME", 0)));
        assertThat(conflict.fields()).containsEntry("processedBy", "reviewer");
        var row = mock(InventorySelectionRepository.Disposition.class);
        for (String state : List.of("REJECTED", "SUPPLEMENTAL")) {
            when(row.disposition()).thenReturn(state);
            var failure = assertThrows(InventoryReviewConflict.class, () -> ReflectionTestUtils.invokeMethod(
                    service, "rejectSubject", actor, current, task, row, "INVENTORY_REVIEW_VERSION_CONFLICT"));
            assertThat(failure.fields()).containsEntry("method", "REJECTED".equals(state) ? "REJECT_EVIDENCE" : state);
        }
    }
}
