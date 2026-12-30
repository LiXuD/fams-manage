package com.fams.inventory;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.inventory.InventoryTaskRepository.Task;

/** Revalidate the account before locking a task. Late reviews have separate task visibility rules. */
final class InventoryReviewAccess {
    private InventoryReviewAccess() { }

    static Current requireAdmin(RequisitionActorContext actors, Actor actor) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) {
            throw new InventoryFailure(403, "INVENTORY_REVIEW_ADMIN_REQUIRED");
        }
        return current;
    }

    static Task lockTask(InventoryTaskRepository tasks, long id) {
        var task = tasks.findTask(id, true);
        if (task == null || "DRAFT".equals(task.taskStatus()) || "DELETED".equals(task.taskStatus())) {
            throw new InventoryFailure(404, "INVENTORY_REVIEW_TASK_NOT_FOUND");
        }
        return task;
    }
}
