package com.fams.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.inventory.InventoryTaskRepository.Task;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InventoryReviewAccessTest {
    @Test
    void revokedRoleFailsOnTheNextLockedRevalidation() {
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(Actor.class);
        var admin = new Current(1L, "reviewer", 2L, 3L, Set.of(Role.ASSET_ADMIN));
        var revoked = new Current(1L, "reviewer", 2L, 3L, Set.of(Role.EMPLOYEE));
        when(actors.revalidateLocked(actor)).thenReturn(admin, revoked);
        assertSame(admin, InventoryReviewAccess.requireAdmin(actors, actor));
        var failure = assertThrows(InventoryFailure.class, () -> InventoryReviewAccess.requireAdmin(actors, actor));
        assertEquals(403, failure.status());
        assertEquals("INVENTORY_REVIEW_ADMIN_REQUIRED", failure.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DRAFT", "DELETED"})
    void hiddenAndMissingTasksReturnTheSameError(String status) {
        var tasks = mock(InventoryTaskRepository.class);
        var task = mock(Task.class);
        when(task.taskStatus()).thenReturn(status);
        when(tasks.findTask(1L, true)).thenReturn(task);
        for (long id : new long[] {1L, 2L}) {
            var failure = assertThrows(InventoryFailure.class, () -> InventoryReviewAccess.lockTask(tasks, id));
            assertEquals(404, failure.status());
            assertEquals("INVENTORY_REVIEW_TASK_NOT_FOUND", failure.getMessage());
        }
    }
}
