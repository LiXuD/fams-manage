package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ReadinessCommandTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryReadinessRepository readiness = mock(InventoryReadinessRepository.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final InventoryTaskRepository.Item item = mock(InventoryTaskRepository.Item.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final UUID key = UUID.randomUUID();
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InventoryReadinessService service = new InventoryReadinessService(db, readiness, tasks,
            mock(InventorySelectionRepository.class), new ObjectMapper(), actors, null, Clock.systemUTC(), null);

    @BeforeEach
    void activeTask() {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(tasks.lockedReviewTask(1)).thenReturn(task);
        when(tasks.lockedItem(1, 2)).thenReturn(item);
        when(task.id()).thenReturn(1L);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(task.expectedCount()).thenReturn(2L);
    }

    @ParameterizedTest
    @CsvSource({"0,0", "1,0", "2,1"})
    void incompleteOrUnexpectedItemCountsPreventTransition(long total, long missing) {
        when(readiness.itemCount(1)).thenReturn(total);
        when(readiness.incompleteCount(1)).thenReturn(missing);
        assertThatThrownBy(() -> waiting("申请复核")).hasMessage("INVENTORY_RESULTS_OR_REASONS_REQUIRED");
        noTransition();
    }

    @Test
    void statusVersionAndTrimmedReasonAreAllChecked() {
        assertThatThrownBy(() -> waiting(" 短 ")).hasMessage("INVENTORY_WAITING_REASON_REQUIRED");
        when(task.version()).thenReturn(1L);
        assertThatThrownBy(() -> waiting("申请复核")).hasMessage("INVENTORY_READINESS_CONTEXT_CHANGED");
        when(task.version()).thenReturn(0L);
        when(task.taskStatus()).thenReturn("COMPLETED");
        assertThatThrownBy(() -> waiting("申请复核")).hasMessage("INVENTORY_READINESS_CONTEXT_CHANGED");
        noTransition();
    }

    @Test
    void cannotReplaceExistingObservationOrResultWithAnExcuse() {
        assertThatThrownBy(() -> record(" 短 ", "1234567890")).hasMessage("INVENTORY_UNOBSERVED_BASIS_REQUIRED");
        assertThatThrownBy(() -> record("无法进入", "短")).hasMessage("INVENTORY_UNOBSERVED_BASIS_REQUIRED");
        when(readiness.observationCount(1, 2, 0)).thenReturn(1L);
        assertThatThrownBy(() -> record("无法进入", "1234567890")).hasMessage("INVENTORY_OBSERVATION_ALREADY_PRESENT");
        when(readiness.observationCount(1, 2, 0)).thenReturn(0L);
        when(readiness.hasRoundResult(2, 0)).thenReturn(true);
        assertThatThrownBy(() -> record("无法进入", "1234567890")).hasMessage("INVENTORY_OBSERVATION_ALREADY_PRESENT");
        when(item.recheckGeneration()).thenReturn(1L);
        assertThatThrownBy(() -> record("无法进入", "1234567890")).hasMessage("INVENTORY_READINESS_CONTEXT_CHANGED");
        noTransition();
    }

    private void waiting(String reason) {
        service.waiting(actor, 1, 0, key, new InventoryReadinessInput.Waiting(reason));
    }

    private void record(String reason, String evidence) {
        service.record(actor, 1, 2, 0, key, new InventoryReadinessInput.Unobserved(0, 0,
                "UNABLE_TO_OBSERVE", reason, evidence));
    }

    private void noTransition() {
        verify(db, never()).update(startsWith("UPDATE fams_inventory_task"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"SELECTED,false,SELECT_EVIDENCE", "ACCEPTED,true,ACCEPT_SELECTED",
            "ACCEPTED,false,ACCEPT_NORMAL", "OPEN,false,NOT_OBSERVED"})
    void readinessDistinguishesSelectedAndOrdinaryAcceptance(String status, boolean selected, String expected) {
        var review = mock(InventorySelectionRepository.Review.class);
        when(review.reviewStatus()).thenReturn(status);
        when(readiness.hasAcceptedSelection(review.itemId(), review.recheckGeneration())).thenReturn(selected);
        String method = ReflectionTestUtils.invokeMethod(service, "reviewMethod", review);
        assertThat(method).isEqualTo(expected);
    }

    @Test
    void staleTaskAndExistingReviewerAreReportedBeforeNewReason() {
        when(task.version()).thenReturn(1L);
        assertThatThrownBy(() -> record("无法进入", "1234567890")).hasMessage("INVENTORY_READINESS_CONTEXT_CHANGED");
        when(task.version()).thenReturn(0L);
        when(item.recheckGeneration()).thenReturn(1L);
        assertThatThrownBy(() -> record("无法进入", "1234567890")).hasMessage("INVENTORY_READINESS_CONTEXT_CHANGED");
        when(item.recheckGeneration()).thenReturn(0L);
        var selections = (InventorySelectionRepository) ReflectionTestUtils.getField(service, "selection");
        var review = mock(InventorySelectionRepository.Review.class);
        when(selections.review(2, 0)).thenReturn(review);
        when(review.reviewerUsername()).thenReturn(null, "winner");
        when(review.reviewedAt()).thenReturn(LocalDateTime.of(2026, 1, 1, 0, 0));
        when(review.reviewStatus()).thenReturn("SELECTED");
        var first = assertThrows(InventoryReviewConflict.class, () -> record("无法进入", "1234567890"));
        assertThat(first.fields()).doesNotContainKey("processedBy");
        var next = assertThrows(InventoryReviewConflict.class, () -> record("无法进入", "1234567890"));
        assertThat(next.fields()).containsEntry("processedBy", "winner");
        noTransition();
    }
}
