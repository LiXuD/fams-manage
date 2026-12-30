package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class DifferencePreparationContractTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final UUID key = UUID.randomUUID();
    private final InventorySelectionRepository selection = mock(InventorySelectionRepository.class);
    private final InventoryDifferenceService service = new InventoryDifferenceService(db, tasks, selection,
            new ObjectMapper(), actors, null, null, null, Clock.systemUTC());

    @BeforeEach
    void reviewable() {
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN)));
        var task = mock(InventoryTaskRepository.Task.class);
        when(task.id()).thenReturn(1L);
        when(tasks.findTask(1, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("WAITING_REVIEW");
        when(task.version()).thenReturn(2L);
    }

    @Test
    void missingObservationStopsPreparation() {
        assertThatThrownBy(this::prepare).hasMessage("INVENTORY_OBSERVATION_NOT_FOUND");
        verify(db, never()).update(contains("INSERT INTO"), any(Object[].class));
    }

    @Test
    void onlyNewDimensionsAdvanceTaskVersion() {
        var row = mock(InventorySelectionRepository.Observation.class);
        when(row.itemId()).thenReturn(null);
        when(row.outcome()).thenReturn("FINDING_REVIEW");
        when(row.receiptJson()).thenReturn("{}");
        when(selection.sharedObservation(1, 3)).thenReturn(row);
        when(selection.hasLockedSubject(3, "FINDING")).thenReturn(true, false);
        assertThat(prepare()).isEqualTo(new SelectionViews.DifferencePrepareReply(0, "1", 2));
        verify(db, never()).update(contains("UPDATE fams_inventory_task"), any(Object[].class));
        assertThat(prepare()).isEqualTo(new SelectionViews.DifferencePrepareReply(1, "1", 3));
        verify(db).update(contains("UPDATE fams_inventory_task"), any(Object[].class));
    }

    private SelectionViews.DifferencePrepareReply prepare() {
        return service.prepare(actor, 1, 2, UUID.randomUUID(), new InventoryDifferenceInput.Prepare(List.of(3L)));
    }
}
