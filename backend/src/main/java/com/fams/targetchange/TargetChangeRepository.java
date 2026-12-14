package com.fams.targetchange;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Repository
@Profile("fams-product")
class TargetChangeRepository {
    private static final String CHANGE_COLUMNS = """
            id,business_type,business_id,item_id,source_snapshot_json,proposed_target_json,
            reason,observed_asset_code,physical_verification,change_status,creator_account_id,
            approver_account_id,decision_reason,version,created_at,decided_at
            """;
    private static final RowMapper<ChangeRow> CHANGE_ROW = (row, index) -> new ChangeRow(
            row.getLong("id"), row.getString("business_type"), row.getLong("business_id"),
            row.getLong("item_id"), row.getString("source_snapshot_json"), row.getString("proposed_target_json"),
            row.getString("reason"), row.getString("observed_asset_code"), row.getString("physical_verification"),
            row.getString("change_status"), row.getLong("creator_account_id"),
            row.getObject("approver_account_id", Long.class), row.getString("decision_reason"),
            row.getLong("version"), readInstant(row.getObject("created_at")), readInstant(row.getObject("decided_at")));
    private static final DataClassRowMapper<Receipt> RECEIPT_ROW = new DataClassRowMapper<>(Receipt.class);

    private final JdbcTemplate db;

    TargetChangeRepository(JdbcTemplate db) {
        this.db = db;
    }

    record ChangeRow(long id, String businessType, long businessId, long itemId, String sourceSnapshotJson,
            String proposedTargetJson, String reason, String observedAssetCode, String physicalVerification,
            String status, long creatorAccountId, Long approverAccountId, String decisionReason, long version,
            Instant createdAt, Instant decidedAt) {
    }

    record ChangeQuery(String businessType, Long creatorAccountId, Long businessId, int page, int size) {
    }

    record ChangePage(List<ChangeRow> rows, long total) {
    }

    record NewChange(String businessType, long businessId, long itemId, String sourceSnapshotJson,
            String proposedTargetJson, String reason, String observedAssetCode, String physicalVerification,
            long creatorAccountId, Timestamp createdAt) {
    }

    record ReceiptKey(long actorAccountId, String operationId, String idempotencyKey) {
    }

    record Receipt(long id, String payloadSha256, String responseBodyJson) {
    }

    record CompletedReceipt(ReceiptKey key, String payloadSha256, String responseBodyJson, long changeId,
            long version, Timestamp createdAt, Timestamp completedAt, Timestamp expiresAt) {
    }

    record Audit(String requestId, long actorAccountId, String actorRole, String action, long changeId,
            long before, long after, Timestamp occurredAt) {
    }

    ChangePage list(ChangeQuery query) {
        String where = " WHERE business_type=?";
        var args = new ArrayList<Object>();
        args.add(query.businessType());
        if (query.creatorAccountId() != null) {
            where += " AND creator_account_id=?";
            args.add(query.creatorAccountId());
        }
        if (query.businessId() != null) {
            where += " AND business_id=?";
            args.add(query.businessId());
        }
        long total = Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_item_target_change" + where, Long.class, args.toArray()));
        args.add(query.size());
        args.add(((long) query.page() - 1) * query.size());
        var rows = db.query("SELECT " + CHANGE_COLUMNS + " FROM fams_item_target_change" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?", CHANGE_ROW, args.toArray());
        return new ChangePage(rows, total);
    }

    ChangeRow find(long id, boolean lock) {
        return db.query("SELECT " + CHANGE_COLUMNS + " FROM fams_item_target_change WHERE id=?"
                + (lock ? " FOR UPDATE" : ""), CHANGE_ROW, id).stream().findFirst().orElse(null);
    }

    boolean hasPendingChange(String businessType, long businessId, long itemId) {
        return !db.queryForList("""
                SELECT id FROM fams_item_target_change
                WHERE business_type=? AND business_id=? AND item_id=? AND change_status='PENDING'
                FOR UPDATE
                """, Long.class, businessType, businessId, itemId).isEmpty();
    }

    long insert(NewChange row) {
        db.update("""
                INSERT INTO fams_item_target_change (business_type,business_id,item_id,source_snapshot_json,
                proposed_target_json,reason,observed_asset_code,physical_verification,creator_account_id,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, row.businessType(), row.businessId(), row.itemId(), row.sourceSnapshotJson(),
                row.proposedTargetJson(), row.reason(), row.observedAssetCode(), row.physicalVerification(),
                row.creatorAccountId(), row.createdAt());
        return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
    }

    void decide(long id, long approver, String result, String reason, Timestamp at) {
        db.update("""
                UPDATE fams_item_target_change SET change_status=?,approver_account_id=?,decision_reason=?,
                decided_at=?,version=version+1 WHERE id=?
                """, result, approver, reason, at, id);
    }

    void openTodo(long changeId, Timestamp at) {
        db.update("""
                INSERT INTO fams_todo (business_type,business_id,todo_type,pool_type,todo_status,opened_at)
                VALUES ('ITEM_TARGET_CHANGE',?,'TARGET_CHANGE_APPROVAL','ASSET_ADMIN','OPEN',?)
                """, changeId, at);
    }

    void closeTodo(long changeId, Timestamp at) {
        db.update("""
                UPDATE fams_todo SET todo_status='CLOSED',closed_at=? WHERE business_type='ITEM_TARGET_CHANGE'
                AND business_id=? AND closed_at IS NULL
                """, at, changeId);
    }

    Receipt lockReceipt(ReceiptKey key) {
        return db.query("""
                SELECT id,payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=? FOR UPDATE
                """, RECEIPT_ROW, key.actorAccountId(), key.operationId(), key.idempotencyKey())
                .stream().findFirst().orElse(null);
    }

    Instant receiptExpiry(long id) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT expires_at FROM fams_idempotency_record WHERE id=?", Timestamp.class, id)).toInstant();
    }

    void deleteReceipt(long id) {
        db.update("DELETE FROM fams_idempotency_record WHERE id=?", id);
    }

    void saveReceipt(CompletedReceipt receipt) {
        ReceiptKey key = receipt.key();
        db.update("""
                INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,payload_sha256,
                result_status,http_status,response_body_json,resource_type,resource_id,resource_version,
                created_at,completed_at,expires_at)
                VALUES (?,?,?,?,'SUCCEEDED',200,?,'ITEM_TARGET_CHANGE',?,?,?,?,?)
                """, key.actorAccountId(), key.operationId(), key.idempotencyKey(), receipt.payloadSha256(),
                receipt.responseBodyJson(), receipt.changeId(), receipt.version(), receipt.createdAt(),
                receipt.completedAt(), receipt.expiresAt());
    }

    void audit(Audit row) {
        db.update("""
                INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,
                resource_id,before_version,after_version,occurred_at,detail_json)
                VALUES (?,?,?,?,'ITEM_TARGET_CHANGE',?,?,?,?,?)
                """, row.requestId(), row.actorAccountId(), row.actorRole(), row.action(), row.changeId(),
                row.before(), row.after(), row.occurredAt(), "{}");
    }

    static Instant readInstant(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return value == null ? null : ((LocalDateTime) value).toInstant(ZoneOffset.UTC);
    }
}
