package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.loss.InventoryLossPort;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class MissingLossGuardTest {
    @Test
    void lateChangesAndIncompleteFactsCannotStartLossWorkflow() {
        var tasks = mock(InventoryTaskRepository.class);
        var task = mock(InventoryTaskRepository.Task.class);
        var readiness = mock(InventoryReadinessRepository.class);
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var current = mock(RequisitionActorContext.Current.class);
        var losses = mock(InventoryLossPort.class);
        var service = new InventoryReadinessService(mock(JdbcTemplate.class), readiness, tasks, null,
                new ObjectMapper(), actors, null, Clock.systemUTC(), losses);
        var key = UUID.randomUUID();
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(tasks.lockedReviewTask(1)).thenReturn(task);
        when(task.taskStatus()).thenReturn("COMPLETED");
        var input = new InventoryReadinessService.MissingLossInput(1L, Instant.EPOCH, "现场", "事实不足");
        Runnable report = () -> service.reportMissing(actor, 1, 2, 3, 0, key, input);
        assertThatThrownBy(report::run).hasMessage("INVENTORY_READINESS_CONTEXT_CHANGED");
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(task.version()).thenReturn(1L);
        assertThatThrownBy(report::run).hasMessage("INVENTORY_READINESS_CONTEXT_CHANGED");
        when(task.version()).thenReturn(0L);
        when(readiness.missingReasonGeneration(3, 1, 2)).thenReturn(null);
        assertThatThrownBy(report::run).hasMessage("INVENTORY_MISSING_REASON_NOT_FOUND");
        verifyNoInteractions(losses);
        when(readiness.missingReasonGeneration(3, 1, 2)).thenReturn(1L);
        assertThatThrownBy(report::run).hasMessage("INVENTORY_MISSING_LOSS_BASIS_REQUIRED");
    }
}
