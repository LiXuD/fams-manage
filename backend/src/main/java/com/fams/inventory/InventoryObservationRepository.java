package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

/** Read projections for observation identity, clock calibration and frozen evidence. */
@Repository
@Profile("fams-product")
class InventoryObservationRepository {
    private static final DataClassRowMapper<Receipt> RECEIPT = new DataClassRowMapper<>(Receipt.class);
    private static final DataClassRowMapper<Calibration> CALIBRATION = new DataClassRowMapper<>(Calibration.class);
    private static final DataClassRowMapper<UploadScope> UPLOAD_SCOPE = new DataClassRowMapper<>(UploadScope.class);

    private static final DataClassRowMapper<PhotoReceipt> PHOTO = new DataClassRowMapper<>(PhotoReceipt.class);

    private final JdbcTemplate db;

    InventoryObservationRepository(JdbcTemplate db) {
        this.db = db;
    }

    Receipt receipt(long taskId, String eventId) {
        return db.query("""
                SELECT actor_account_id,binding_id,payload_sha256,CAST(receipt_json AS CHAR) AS receipt_json
                FROM fams_inventory_observation WHERE task_id=? AND client_event_id=?
                """, RECEIPT, taskId, eventId).stream().findFirst().orElse(null);
    }

    Long observationId(long taskId, String eventId) {
        return db.queryForObject("SELECT id FROM fams_inventory_observation WHERE task_id=? AND client_event_id=?",
                Long.class, taskId, eventId);
    }

    Calibration calibration(String id) {
        return db.query("""
                SELECT client_time,server_time,actor_account_id,binding_id,device_id
                FROM fams_inventory_clock_calibration WHERE id=?
                """, CALIBRATION, id).stream().findFirst().orElse(null);
    }

    String roundFactHash(long itemId, long generation) {
        return db.queryForList("""
                SELECT fact_sha256 FROM fams_inventory_round_result WHERE item_id=? AND recheck_generation=?
                """, String.class, itemId, generation).stream().findFirst().orElse(null);
    }

    UploadScope uploadScope(long taskId, String eventId, boolean lock) {
        return db.query("""
                SELECT id,actor_account_id,binding_id,device_id,discarded_at
                FROM fams_inventory_upload_scope WHERE task_id=? AND client_event_id=?
                """ + (lock ? " FOR UPDATE" : ""), UPLOAD_SCOPE, taskId, eventId).stream().findFirst().orElse(null);
    }

    PhotoReceipt photoReceipt(long scopeId, String photoId) {
        return db.query("""
                SELECT object_id,content_sha256,original_filename FROM fams_inventory_photo_receipt
                WHERE scope_id=? AND client_photo_id=?
                """, PHOTO, scopeId, photoId).stream().findFirst().orElse(null);
    }

    boolean hasObservation(long taskId, String eventId) {
        return !db.queryForList("SELECT id FROM fams_inventory_observation WHERE task_id=? AND client_event_id=?",
                Long.class, taskId, eventId).isEmpty();
    }

    boolean containsResponsibleEmployee(long taskId, String employeeId) {
        Long count = db.queryForObject("""
                SELECT COUNT(*) FROM fams_inventory_item WHERE task_id=?
                  AND (JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.responsibleEmployeeId'))=?
                    OR JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.departmentResponsibleEmployeeId'))=?)
                """, Long.class, taskId, employeeId, employeeId);
        return count != null && count > 0;
    }

    record Receipt(long actorAccountId, Long bindingId, String payloadSha256, String receiptJson) {}

    record Calibration(LocalDateTime clientTime, LocalDateTime serverTime, long actorAccountId, Long bindingId,
            String deviceId) {}

    record UploadScope(long id, long actorAccountId, Long bindingId, String deviceId, LocalDateTime discardedAt) {}

    record PhotoReceipt(String objectId, String contentSha256, String originalFilename) {}
}
