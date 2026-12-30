package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Repository
@Profile("fams-product")
class InventorySynchronizationRepository {
    private static final String PARTICIPANTS = " FROM fams_inventory_participant WHERE task_id=?";
    private static final DataClassRowMapper<Task> TASK = new DataClassRowMapper<>(Task.class);
    private static final DataClassRowMapper<Participant> PARTICIPANT = new DataClassRowMapper<>(Participant.class);
    private static final DataClassRowMapper<Device> DEVICE = new DataClassRowMapper<>(Device.class);
    private static final DataClassRowMapper<Declaration> DECLARATION = new DataClassRowMapper<>(Declaration.class);
    private static final DataClassRowMapper<Receipt> RECEIPT = new DataClassRowMapper<>(Receipt.class);

    private final JdbcTemplate db;

    InventorySynchronizationRepository(JdbcTemplate db) {
        this.db = db;
    }

    record Task(String taskStatus, long version, long assignmentVersion) {}

    record Participant(long accountId, LocalDateTime revokedAt) {}

    record Device(Long bindingId, String deviceId) {}

    record Declaration(long id, long bindingVersion, long assignmentVersion, long observationWatermark,
            long unresolvedCount, LocalDateTime declaredAt) {}

    record Receipt(long actorAccountId, long bindingId, String payloadSha256, String responseJson) {}

    long saveDeclaration(long taskId, long accountId, long binding, Long bindingVersion,
            InventorySynchronizationInput.Declaration input, String digest, Instant declaredAt) {
        db.update("""
                INSERT INTO fams_inventory_sync_declaration
                    (task_id,actor_account_id,binding_id,binding_version,device_id,assignment_version,
                     observation_watermark,queue_digest,unresolved_count,declared_at)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, taskId, accountId, binding, bindingVersion, input.deviceId().toString(), input.assignmentVersion(),
                Long.parseLong(input.observationWatermark()), digest, input.unresolvedCount(), Timestamp.from(declaredAt));
        return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
    }

    Task lockedTask(long id) {
        return db.query("""
                SELECT task_status, version, assignment_version FROM fams_inventory_task
                WHERE id=? AND task_status<>'DELETED' FOR UPDATE
                """, TASK, id).stream().findFirst()
                .orElseThrow(() -> new InventoryFailure(404, "INVENTORY_TASK_NOT_FOUND"));
    }

    List<Participant> participants(long taskId, int size, long offset) {
        return db.query("SELECT account_id,revoked_at" + PARTICIPANTS + " ORDER BY account_id LIMIT ? OFFSET ?",
                PARTICIPANT, taskId, size, offset);
    }

    long participantCount(long taskId) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + PARTICIPANTS, Long.class, taskId));
    }

    List<Device> devices(long taskId, long actorId) {
        return db.query("""
                SELECT binding_id,device_id FROM fams_inventory_observation WHERE task_id=? AND actor_account_id=?
                UNION SELECT binding_id,device_id FROM fams_inventory_sync_declaration WHERE task_id=? AND actor_account_id=?
                ORDER BY binding_id,device_id
                """, DEVICE, taskId, actorId, taskId, actorId);
    }

    Declaration declaration(long taskId, long actorId, Long bindingId, String device) {
        return db.query("""
                SELECT id,binding_version,assignment_version,observation_watermark,unresolved_count,declared_at
                FROM fams_inventory_sync_declaration
                WHERE task_id=? AND actor_account_id=? AND binding_id<=>? AND device_id=? ORDER BY id DESC LIMIT 1
                """, DECLARATION, taskId, actorId, bindingId, device).stream().findFirst().orElse(null);
    }

    long watermark(long taskId, long actorId, Long bindingId, String device) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT COALESCE(MAX(id),0) FROM fams_inventory_observation
                WHERE task_id=? AND actor_account_id=? AND binding_id<=>? AND device_id=?
                """, Long.class, taskId, actorId, bindingId, device));
    }

    Receipt receipt(long taskId, UUID key) {
        return db.query("""
                SELECT actor_account_id,binding_id,payload_sha256,CAST(response_json AS CHAR) AS response_json
                FROM fams_inventory_sync_receipt WHERE task_id=? AND request_id=?
                """, RECEIPT, taskId, key.toString()).stream().findFirst().orElse(null);
    }
}
