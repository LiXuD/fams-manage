package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class JointSubjectGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventorySelectionRepository selections = mock(InventorySelectionRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final InventoryDifferenceService service = new InventoryDifferenceService(db, null, selections,
            new ObjectMapper(), null, null, null, null, Clock.systemUTC());
    private final InventoryDifferenceInput.Subject first = new InventoryDifferenceInput.Subject(1, "LOCATION", 0);
    private final InventoryDifferenceInput.Subject second = new InventoryDifferenceInput.Subject(2, "LOCATION", 0);

    @Test
    void jointDecisionNeedsDistinctSubjectsOnOneItem() {
        when(task.id()).thenReturn(3L);
        reject("INVENTORY_REVIEW_JOINT_ASSET_REQUIRED");
        reject("INVENTORY_REVIEW_SUBJECT_NOT_FOUND", first);
        subject(1, null);
        reject("INVENTORY_FINDING_BUSINESS_REQUIRED", first);
        subject(1, 4L);
        reject("INVENTORY_REVIEW_SUBJECT_DUPLICATE", first, first);
        subject(2, 5L);
        reject("INVENTORY_REVIEW_JOINT_ASSET_REQUIRED", first, second);
        subject(2, 4L);
        assertThat(lock(first, second)).extracting(InventorySelectionRepository.Subject::observationId)
                .containsExactly(1L, 2L);
    }

    @Test
    void closedSubjectExplainsConflictAndRecordsAudit() {
        when(task.id()).thenReturn(3L);
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        var closed = new InventorySelectionRepository.Subject(1, "LOCATION", 3, 4L, 0,
                "CLOSED", "NOTE", "已核对", "凭证", 5L, "reviewer", LocalDateTime.of(2026, 1, 1, 0, 0), 0);
        when(selections.lockedSubject(3, 1, "LOCATION")).thenReturn(closed);
        var failure = assertThrows(InventoryReviewConflict.class, () -> lock(first));
        assertThat(failure).hasMessage("INVENTORY_REVIEW_VERSION_CONFLICT");
        assertThat(failure.fields()).containsEntry("processedBy", "reviewer").containsEntry("method", "NOTE")
                .containsEntry("result", "CLOSED").containsKeys("processedAt", "reviewed_at");
        verify(db).update(contains("INSERT INTO fams_audit_event"), any(Object[].class));
    }

    private void subject(long observation, Long item) {
        when(selections.lockedSubject(3, observation, "LOCATION")).thenReturn(
                new InventorySelectionRepository.Subject(observation, "LOCATION", 3, item, 0,
                        "OPEN", null, null, null, null, null, null, 0));
    }

    private void reject(String code, InventoryDifferenceInput.Subject... subjects) {
        assertThatThrownBy(() -> lock(subjects)).isInstanceOf(InventoryFailure.class).hasMessage(code);
    }

    private List<InventorySelectionRepository.Subject> lock(InventoryDifferenceInput.Subject... subjects) {
        var input = new InventoryDifferenceInput.Decision(List.of(subjects), 1, "NOTE", "已核对",
                "原始凭证与现场信息已核对", null, null);
        return ReflectionTestUtils.invokeMethod(service, "lockJointSubjects", actor, current, task, input);
    }

    @ParameterizedTest
    @CsvSource({"INVALID,0,IN_PROGRESS,INVENTORY_REVIEW_METHOD_INVALID",
            "BOOK_CORRECT,1,IN_PROGRESS,INVENTORY_REVIEW_TASK_CHANGED",
            "BOOK_CORRECT,0,COMPLETED,INVENTORY_REVIEW_TASK_CHANGED",
            "BOOK_CORRECT,0,IN_PROGRESS,INVENTORY_REVIEW_ASSET_CHANGED",
            "REFRESH_TRANSFER,0,IN_PROGRESS,INVENTORY_TRANSFER_LINK_REQUIRED",
            "CONTINUE_SEARCH,0,IN_PROGRESS,INVENTORY_SEARCH_DIMENSION_INVALID",
            "FORMAL_TRANSFER,0,IN_PROGRESS,INVENTORY_TRANSFER_TARGET_REQUIRED"})
    void decisionGuardsPrecedeAnyResolution(String method, long version, String status, String code) {
        var tasks = mock(InventoryTaskRepository.class);
        var actors = mock(RequisitionActorContext.class);
        var assets = mock(AssetInventoryReviewPort.class);
        var decisions = new InventoryDifferenceService(db, tasks, selections, new ObjectMapper(), actors,
                assets, null, null, Clock.systemUTC());
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        when(tasks.findTask(3, true)).thenReturn(task);
        when(task.id()).thenReturn(3L);
        when(task.taskStatus()).thenReturn(status);
        subject(1, 4L);
        when(selections.lockedAssetId(3, 4)).thenReturn(5L);
        when(assets.matchesVersion(5, 1)).thenReturn(!"BOOK_CORRECT".equals(method));
        when(selections.latestTransferId(1, "LOCATION")).thenReturn(null);
        var input = new InventoryDifferenceInput.Decision(List.of(first), 1, method, "已核对",
                "原始凭证与现场信息已核对", null, null);
        assertThatThrownBy(() -> decisions.decide(actor, 3, version, UUID.randomUUID(), input)).hasMessage(code);
        verify(db, never()).update(contains("UPDATE fams_inventory_task"), any(Object[].class));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void repairContextRequiresCurrentAsset(boolean present) {
        var tasks = mock(InventoryTaskRepository.class);
        var actors = mock(RequisitionActorContext.class);
        var assets = mock(AssetInventoryReviewPort.class);
        var decisions = new InventoryDifferenceService(db, tasks, selections, new ObjectMapper(), actors,
                assets, null, null, Clock.systemUTC());
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(tasks.findTask(3, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        var subject = mock(InventorySelectionRepository.Subject.class);
        when(subject.itemId()).thenReturn(4L);
        when(selections.lockedSubject(3, 1, "CONDITION")).thenReturn(subject);
        var observation = mock(InventorySelectionRepository.RepairObservation.class);
        when(observation.outcome()).thenReturn("DIFFERENCE_REVIEW");
        when(observation.factsJson()).thenReturn("{\"actual\":{\"condition\":\"DAMAGED\"}}");
        when(selections.repairObservation(3, 1)).thenReturn(observation);
        var item = mock(InventoryTaskRepository.Item.class);
        when(item.assetId()).thenReturn(5L);
        when(tasks.sharedItem(3, 4)).thenReturn(item);
        if (!present) {
            assertThatThrownBy(() -> decisions.repairContext(actor, 3, 1)).hasMessage("INVENTORY_REVIEW_ASSET_CHANGED");
            return;
        }
        when(assets.contexts(List.of(5L), Instant.EPOCH)).thenReturn(Map.of(5L,
                new AssetInventoryReviewPort.Context("{\"name\":\"设备\"}", List.of())));
        assertThat(decisions.repairContext(actor, 3, 1).assetId()).isEqualTo("5");
    }
}
