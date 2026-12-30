package com.fams.inventory;

import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.inventory.InventoryTaskRepository.Task;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.temporal.ChronoUnit;

/** Review writes record the live version. Late evidence keeps the original sealed task version. */
final class InventoryReviewAudit {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;

    InventoryReviewAudit(JdbcTemplate db, ObjectMapper json, Clock clock) {
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    void review(Actor actor, Current current, Task task, String action, Object detail) {
        String body = json.writeValueAsString(detail);
        event(task.id(), current.id(), action, body, now());
        Long after = db.queryForObject("SELECT version FROM fams_inventory_task WHERE id=?", Long.class, task.id());
        audit(actor, current, task, action, body, after, now());
    }

    void late(Actor actor, Current current, Task task, String action, Object detail) {
        String body = json.writeValueAsString(detail);
        var time = now();
        event(task.id(), current.id(), action, body, time);
        audit(actor, current, task, action, body, task.version(), time);
    }

    private void event(long taskId, long actorId, String action, String body, Timestamp time) {
        db.update("""
                INSERT INTO fams_inventory_task_event(task_id,actor_account_id,action,detail_json,occurred_at)
                VALUES (?,?,?,?,?)
                """, taskId, actorId, action, body, time);
    }

    private void audit(Actor actor, Current current, Task task, String action, String body, Long after, Timestamp time) {
        db.update("""
                INSERT INTO fams_audit_event(request_id,actor_account_id,actor_role,action,resource_type,resource_id,
                    before_version,after_version,occurred_at,detail_json)
                VALUES (?,?,'ASSET_ADMIN',?,'INVENTORY_TASK',?,?,?,?,?)
                """, actor.requestId().toString(), current.id(), action, task.id(), task.version(), after, time, body);
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MILLIS));
    }
}
