package com.fams.scrap;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Repository;

/** Transactional reads for scrap transitions and their stored receipts. */
@Repository
@Profile("fams-product")
class ScrapReviewRepository {
    record Request(long id, long assetId, long creatorAccountId, Long processorAccountId, String sourceType,
            Long sourceBusinessId, Long sourceItemId, String initialBatchId, Integer initialSheetRow,
            String sourceSnapshotJson, String requestStatus, String decisionSnapshotJson, String executionSnapshotJson,
            long assetVersion, long ownershipVersion, long version, Instant updatedAt) {}

    record Disposition(long processorAccountId, String status, long version) {}

    record DispositionCompletion(String status, String snapshotJson) {}

    record InitialFactoryProof(long roundId, long version, String providerName, Instant dispatchedAt,
            String method, Instant occurredAt) {}

    record StoredReceipt(String payloadSha256, String responseJson) {}

    record ReceiptWrite(long actorId, String operation, UUID key, long requestId,
            String payloadSha256, String responseJson, Instant createdAt) {}

    private final JdbcTemplate db;

    ScrapReviewRepository(JdbcTemplate db) {
        this.db = db;
    }

    Request lockRequest(long id) {
        return db.query("""
                SELECT id,asset_id,creator_account_id,processor_account_id,source_type,source_business_id,
                    source_item_id,initial_batch_id,initial_sheet_row,source_snapshot_json,request_status,
                    decision_snapshot_json,execution_snapshot_json,asset_version,ownership_version,version,updated_at
                FROM fams_scrap_request WHERE id=? FOR UPDATE
                """, (row, index) -> new Request(row.getLong("id"), row.getLong("asset_id"),
                row.getLong("creator_account_id"), row.getObject("processor_account_id", Long.class),
                row.getString("source_type"), row.getObject("source_business_id", Long.class),
                row.getObject("source_item_id", Long.class), row.getString("initial_batch_id"),
                row.getObject("initial_sheet_row", Integer.class), row.getString("source_snapshot_json"),
                row.getString("request_status"), row.getString("decision_snapshot_json"),
                row.getString("execution_snapshot_json"), row.getLong("asset_version"),
                row.getLong("ownership_version"), row.getLong("version"), instant(row, "updated_at")),
                id).stream().findFirst().orElse(null);
    }

    List<Long> lockProcessors(long requestId) {
        return db.queryForList("SELECT processor_account_id FROM fams_scrap_request WHERE id=? FOR UPDATE",
                Long.class, requestId);
    }

    Disposition lockDisposition(long requestId) {
        return db.query("""
                SELECT processor_account_id,disposition_status,version
                FROM fams_scrap_disposition WHERE request_id=? FOR UPDATE
                """, (row, index) -> new Disposition(row.getLong("processor_account_id"),
                row.getString("disposition_status"), row.getLong("version")), requestId)
                .stream().findFirst().orElse(null);
    }

    boolean lockOpenCorrection(long requestId) {
        return !db.queryForList("""
                SELECT id FROM fams_scrap_correction WHERE request_id=? AND active_guard=1 FOR UPDATE
                """, Long.class, requestId).isEmpty();
    }

    boolean lockOpenReversal(long requestId) {
        return !db.queryForList("""
                SELECT id FROM fams_scrap_reversal WHERE request_id=? AND active_guard=1 FOR UPDATE
                """, Long.class, requestId).isEmpty();
    }

    boolean lockOpenRecovery(long requestId) {
        return !db.queryForList("""
                SELECT id FROM fams_scrap_recovery WHERE request_id=? AND active_guard=1 FOR UPDATE
                """, Long.class, requestId).isEmpty();
    }

    String lockDispositionStatus(long requestId) {
        return db.queryForList("""
                SELECT disposition_status FROM fams_scrap_disposition WHERE request_id=? FOR UPDATE
                """, String.class, requestId).stream().findFirst().orElse(null);
    }

    DispositionCompletion lockDispositionCompletion(long requestId) {
        return db.query("""
                SELECT disposition_status,completion_snapshot_json
                FROM fams_scrap_disposition WHERE request_id=? FOR UPDATE
                """, (row, index) -> new DispositionCompletion(row.getString("disposition_status"),
                row.getString("completion_snapshot_json")), requestId).stream().findFirst().orElse(null);
    }

    boolean lockActiveCustodian(long employeeId) {
        return !db.queryForList("""
                SELECT e.id FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                WHERE e.id=? AND e.status='ACTIVE' AND o.status='ACTIVE' FOR UPDATE
                """, Long.class, employeeId).isEmpty();
    }

    boolean lockActiveCustodian(long employeeId, long version) {
        return !db.queryForList("""
                SELECT e.id FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                WHERE e.id=? AND e.version=? AND e.status='ACTIVE' AND o.status='ACTIVE' FOR UPDATE
                """, Long.class, employeeId, version).isEmpty();
    }

    String lockOperatorName(long employeeId, long version) {
        return db.queryForList("""
                SELECT e.name FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                WHERE e.id=? AND e.version=? AND e.status='ACTIVE' AND o.status='ACTIVE' FOR UPDATE
                """, String.class, employeeId, version).stream().findFirst().orElse(null);
    }

    InitialFactoryProof lockInitialFactoryProof(Request request) {
        return db.query("""
                SELECT f.id AS round_id,f.version,f.provider_name,f.dispatched_at,d.method,d.occurred_at
                FROM fams_initial_factory_disposition d JOIN fams_repair_factory_round f ON f.id=d.round_id
                JOIN fams_repair_request r ON r.id=f.repair_id
                WHERE d.id=? AND r.id=? AND f.asset_id=? AND r.initial_batch_id=? AND r.initial_sheet_row=?
                  AND f.initial_source AND f.round_status='DISPATCHED' AND f.received_at IS NULL
                FOR UPDATE
                """, (row, index) -> new InitialFactoryProof(row.getLong("round_id"), row.getLong("version"),
                row.getString("provider_name"), instant(row, "dispatched_at"), row.getString("method"),
                instant(row, "occurred_at")), request.sourceItemId(), request.sourceBusinessId(),
                request.assetId(), request.initialBatchId(), request.initialSheetRow()).stream().findFirst().orElse(null);
    }

    Long lockPendingDispositionVersion(long requestId) {
        return db.queryForList("""
                SELECT version FROM fams_scrap_disposition
                WHERE request_id=? AND disposition_status='PENDING_DISPOSITION' FOR UPDATE
                """, Long.class, requestId).stream().findFirst().orElse(null);
    }

    boolean lockOpenScrapBusinessLock(long assetId, long requestId) {
        return !db.queryForList("""
                SELECT id FROM fams_asset_business_lock WHERE business_type='SCRAP'
                    AND asset_id=? AND business_id=? AND business_item_id=?
                    AND released_at IS NULL FOR UPDATE
                """, Long.class, assetId, requestId, requestId).isEmpty();
    }

    StoredReceipt lockReceipt(long actorId, String operation, UUID key) {
        return db.query("""
                SELECT payload_sha256,response_json FROM fams_scrap_receipt
                WHERE actor_account_id=? AND operation=? AND request_id=? FOR UPDATE
                """, (row, index) -> new StoredReceipt(row.getString("payload_sha256"),
                row.getString("response_json")), actorId, operation, key.toString()).stream().findFirst().orElse(null);
    }

    void insertReceipt(ReceiptWrite receipt) {
        db.update("""
                INSERT INTO fams_scrap_receipt
                    (actor_account_id,operation,request_id,scrap_request_id,payload_sha256,response_json,created_at)
                VALUES (?,?,?,?,?,?,?)
                """, receipt.actorId(), receipt.operation(), receipt.key().toString(), receipt.requestId(),
                receipt.payloadSha256(), receipt.responseJson(), receipt.createdAt());
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Object value = JdbcUtils.getResultSetValue(row, row.findColumn(column));
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.toInstant(ZoneOffset.UTC);
        }
        throw new SQLException("Expected a non-null timestamp in column " + column);
    }
}
