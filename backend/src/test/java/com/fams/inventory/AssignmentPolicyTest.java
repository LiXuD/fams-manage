package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.InventoryExecutorPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AssignmentPolicyTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final RequisitionActorContext identities = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InventoryExecutorPort executors = mock(InventoryExecutorPort.class);
    private final InventoryService service = new InventoryService(db, tasks, new ObjectMapper(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), identities, executors, null, null);
    private final InventoryInput.Draft draft = new InventoryInput.Draft("新任务",
            new InventoryInput.Range(1L, null, null, null, null, null, null, null),
            Instant.EPOCH, Instant.EPOCH.plusSeconds(10));

    @BeforeEach
    void admin() {
        when(identities.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(
                1, "admin", 2, 3, Set.of(Role.ASSET_ADMIN)));
    }

    @Test
    void deletedStaleOrDifferentScopeTasksCannotBeCopied() {
        when(tasks.task(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("DELETED");
        assertThatThrownBy(this::copy).hasMessage("INVENTORY_VERSION_OR_STATE_CONFLICT");
        when(task.taskStatus()).thenReturn("COMPLETED");
        when(task.version()).thenReturn(1L);
        assertThatThrownBy(this::copy).hasMessage("INVENTORY_VERSION_OR_STATE_CONFLICT");
        when(task.version()).thenReturn(0L);
        when(task.rangeJson()).thenReturn("{}");
        assertThatThrownBy(this::copy).hasMessage("INVENTORY_COPY_RANGE_CHANGED");
        verifyNoInteractions(db);
    }

    @Test
    void reassigningCannotSilentlyDiscardExistingObservations() {
        when(tasks.task(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        reject(false, "INVENTORY_EXECUTOR_UNAVAILABLE");
        when(executors.eligible(4)).thenReturn(true);
        assertThatThrownBy(() -> assign(List.of(3L, 3L), false)).hasMessage("INVENTORY_DUPLICATE_ITEM");
        var item = mock(InventoryTaskRepository.Item.class);
        when(tasks.lockedItem(2, 3)).thenReturn(item);
        when(item.executorAccountId()).thenReturn(4L);
        reject(false, "INVENTORY_EXECUTOR_UNCHANGED");
        when(tasks.reviewed(3, 0)).thenReturn(true);
        reject(false, "INVENTORY_RECHECK_REQUIRED");
        when(task.taskStatus()).thenReturn("WAITING_REVIEW");
        reject(false, "INVENTORY_RECHECK_REQUIRED");
        verifyNoInteractions(db);
        when(tasks.participantRevoked(2, 4)).thenReturn(true);
        reject(true, "INVENTORY_PARTICIPATION_REVOKED");
        verify(db, never()).update(startsWith("UPDATE fams_inventory_task SET"), any(Object[].class));
    }

    @Test
    void idempotentCopyAndAssignmentReturnStoredTaskWithoutNewWrites() {
        var assignment = new InventoryInput.Assign(List.of(3L), 4, false, "交接");
        stored("copy:2", draft);
        stored("assign:2", assignment);
        assertThat(copy().id()).isEqualTo("5");
        assertThat(assign(List.of(3L), false).id()).isEqualTo("5");
        verifyNoInteractions(db, executors);
    }

    private void stored(String operation, Object input) {
        String hash = ReflectionTestUtils.invokeMethod(service, "fingerprint", 0L, input);
        String result = """
                {"id":5,"task_status":"DRAFT","expected_count":1,"captured_result_count":0,
                 "assignment_version":1,"version":1,"creator_account_id":1}
                """;
        var replay = new InventoryTaskRepository.Receipt(6, LocalDateTime.of(2026, 1, 1, 0, 0), hash, result);
        when(tasks.lockedReceipt(1, "inventory:" + operation, "key")).thenReturn(replay);
    }

    private InventoryViews.InventoryTaskRow copy() {
        return service.copy(actor, 2, 0, "key", draft);
    }

    private InventoryViews.InventoryTaskRow assign(List<Long> ids, boolean recheck) {
        return service.assign(actor, 2, 0, "key", new InventoryInput.Assign(ids, 4, recheck, "交接"));
    }

    private void reject(boolean recheck, String code) {
        assertThatThrownBy(() -> assign(List.of(3L), recheck)).isInstanceOf(InventoryFailure.class).hasMessage(code);
    }

    @Test
    void cancellationReplayDoesNotReopenOrWriteTask() {
        var reason = new InventoryInput.Reason("取消盘点");
        stored("cancel:2", reason);
        assertThat(service.end(actor, 2, 0, "key", "cancel", reason).id()).isEqualTo("5");
        verify(tasks, never()).task(2, true);
        verifyNoInteractions(db);
    }

    @Test
    void terminationNeedsResultsAndUnknownActionCannotChangeTask() {
        when(tasks.task(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("READY");
        var reason = new InventoryInput.Reason("结束盘点");
        when(db.queryForObject("SELECT COALESCE(SUM(result_count),0) FROM fams_inventory_item WHERE task_id=?",
                Long.class, 2L)).thenReturn(0L);
        assertThatThrownBy(() -> service.end(actor, 2, 0, "key", "terminate", reason))
                .hasMessage("INVENTORY_USE_CANCEL");
        assertThatThrownBy(() -> service.end(actor, 2, 0, "key", "unknown", reason))
                .hasMessage("INVENTORY_ACTION_INVALID");
        verify(db, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void startAndRevisionReplaysSkipMutations() {
        stored("revise:2", draft);
        stored("start:2", Map.of());
        assertThat(service.revise(actor, 2, 0, "key", draft).id()).isEqualTo("5");
        assertThat(service.start(actor, 2, 0, "key").id()).isEqualTo("5");
        verifyNoInteractions(db);
    }

    @Test
    void deletedTaskDoesNotExposeDetail() {
        when(tasks.task(2, false)).thenReturn(task);
        when(task.taskStatus()).thenReturn("DELETED");
        assertThatThrownBy(() -> service.detail(actor, 2, 1, 10)).hasMessage("INVENTORY_TASK_NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 2})
    void previewCountMustMatchFrozenRange(long count) {
        when(tasks.task(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("DRAFT");
        when(task.rangeJson()).thenReturn("{}");
        when(tasks.frozenDigest(eq(2L), any())).thenReturn(new InventoryViews.InventoryPreviewDigest(1, "digest"));
        assertThatThrownBy(() -> service.publish(actor, 2, 0, "key", new InventoryInput.Publish("digest", count)))
                .hasMessage("INVENTORY_PREVIEW_CHANGED");
        verifyNoInteractions(db);
    }

    @Test
    void expiredRevisionReceiptRechecksLiveTaskInsteadOfReturningStaleSuccess() {
        var time = LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);
        when(tasks.lockedReceipt(1, "inventory:revise:2", "key"))
                .thenReturn(new InventoryTaskRepository.Receipt(8, time, "expired", "{}"));
        when(tasks.task(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        assertThatThrownBy(() -> service.revise(actor, 2, 0, "key", draft))
                .hasMessage("INVENTORY_VERSION_OR_STATE_CONFLICT");
        verify(db).update("DELETE FROM fams_idempotency_record WHERE id=?", 8L);
        for (boolean overdue : List.of(true, false)) {
            when(task.dueAt()).thenReturn(overdue ? time : time.plusSeconds(1));
            InventoryViews.InventoryTaskAdminView view = ReflectionTestUtils.invokeMethod(service, "taskView", task, true);
            assertThat(view.overdue()).isEqualTo(overdue);
        }
    }

    @Test
    void liveDraftRevisionValidatesDatesBeforeMutation() {
        when(tasks.task(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("DRAFT");
        var invalid = mock(InventoryInput.Draft.class);
        when(invalid.name()).thenReturn(" ");
        assertThatThrownBy(() -> service.revise(actor, 2, 0, "key", invalid)).isInstanceOf(InventoryFailure.class);
        verifyNoInteractions(db);
    }
}
