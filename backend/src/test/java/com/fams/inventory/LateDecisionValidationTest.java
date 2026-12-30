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

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class LateDecisionValidationTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final UUID key = UUID.randomUUID();
    private final InventoryLateRepository late = mock(InventoryLateRepository.class);
    private final InventoryLateService service = new InventoryLateService(db, late, tasks, new ObjectMapper(),
            actors, mock(InventoryLateEvidencePort.class), mock(InventoryService.class), Clock.systemUTC());

    @BeforeEach
    void terminalTask() {
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN)));
        var task = mock(InventoryTaskRepository.Task.class);
        when(task.id()).thenReturn(1L);
        when(tasks.findTask(1, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("COMPLETED");
        when(late.lateCase(1, 3)).thenReturn(mock(InventoryLateRepository.LateCase.class));
    }

    @ParameterizedTest
    @CsvSource({"OTHER,有效理由,有效证据", "NOTE,' ab ',有效证据", "NOTE,有效理由,' xy '"})
    void invalidMethodAndTrimmedEvidenceDoNotCreateDecision(String method, String reason, String proof) {
        var input = new InventoryLateInput(method, reason, proof, null);
        assertThatThrownBy(() -> service.decide(actor, 1, 3, 0, key, input))
                .isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_LATE_DECISION_INVALID");
        verify(db, never()).update(contains("INSERT INTO"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"99,false", "100,true"})
    void preparationSignalsPossibleNextPageOnlyAtLimit(int count, boolean more) {
        var rows = java.util.stream.LongStream.rangeClosed(1, count).boxed().toList();
        when(late.pendingObservations(1)).thenReturn(rows);
        var result = service.prepare(actor, 1, 0, key);
        assertThat(result.prepared()).isEqualTo(count);
        assertThat(result.moreMayRemain()).isEqualTo(more);
        assertThat(result.supplementOnly()).isTrue();
    }

    @Test
    void staleMiniPreparationLinksToMiniReadOnlyTask() {
        when(actor.miniToken()).thenReturn("fixture");
        var failure = assertThrows(InventoryReviewConflict.class, () -> service.prepare(actor, 1, 1, key));
        assertThat(failure.fields()).containsEntry("readOnlyUrl", "/api/v1/mini/inventory-late/tasks/1");
        verify(late, never()).pendingObservations(1);
    }

    @Test
    void missingLateCaseAndRunningTaskAreRejected() {
        when(late.lateCase(1, 3)).thenReturn(null);
        assertThatThrownBy(() -> service.decide(actor, 1, 3, 0, key,
                new InventoryLateInput("NOTE", "已核对", "已核对", null))).hasMessage("INVENTORY_LATE_CASE_NOT_FOUND");
        when(tasks.findTask(1, true).taskStatus()).thenReturn("IN_PROGRESS");
        assertThatThrownBy(() -> service.prepare(actor, 1, 0, key))
                .hasMessage("INVENTORY_LATE_TERMINAL_TASK_REQUIRED");
    }
}
