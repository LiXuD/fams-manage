package com.fams.inbound;

import java.util.List;
import java.util.Objects;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Locked facts used to validate an inbound ownership change. */
@Repository
@Profile("fams-product")
class InboundReassignmentRepository {
    record Receipt(long version, String status) {}
    record Owner(long id, long processorAccountId, long ownershipVersion,
            Long unavailableOwnershipVersion, String unavailableReason) {}
    record TargetAccount(Long employeeId, String status, boolean initialPasswordRequired) {}
    record StoredReply(String payloadSha256, String responseJson) {}
    record Item(long id, long assetId, long version, String status, String assetCode, long warehouseId, long locationId) {}

    private final JdbcTemplate db;

    InboundReassignmentRepository(JdbcTemplate db) {
        this.db = db;
    }

    Receipt lockReceipt(long id) {
        return db.query("SELECT version,receipt_status FROM fams_inbound_receipt WHERE id=? FOR UPDATE",
                (rs, rowNum) -> new Receipt(rs.getLong("version"), rs.getString("receipt_status")), id)
                .stream().findFirst().orElse(null);
    }

    List<Owner> lockOwners(long receiptId) {
        return db.query("""
                SELECT id,processor_account_id,ownership_version,unavailable_ownership_version,unavailable_reason
                FROM fams_inbound_processing_ownership WHERE receipt_id=? AND archived_at IS NULL FOR UPDATE
                """, (rs, rowNum) -> new Owner(rs.getLong("id"), rs.getLong("processor_account_id"),
                rs.getLong("ownership_version"), rs.getObject("unavailable_ownership_version", Long.class),
                rs.getString("unavailable_reason")), receiptId);
    }

    List<InboundViews.Operator> operators(long currentProcessor) {
        return db.query("""
                SELECT a.id,e.name FROM fams_system_account a
                JOIN fams_employee e ON e.id=a.employee_id JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=a.id
                WHERE a.status='ENABLED' AND a.initial_password_required=FALSE AND e.status='ACTIVE'
                  AND o.status='ACTIVE' AND r.role_code='WAREHOUSE_OPERATOR' AND a.id<>? ORDER BY a.id
                """, (rs, rowNum) -> new InboundViews.Operator(rs.getString("id"), rs.getString("name")),
                currentProcessor);
    }

    StoredReply lockReply(long actorId, String operation, String key) {
        return db.query("""
                SELECT payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=? FOR UPDATE
                """, (rs, rowNum) -> new StoredReply(rs.getString("payload_sha256"), rs.getString("response_body_json")),
                actorId, operation, key).stream().findFirst().orElse(null);
    }

    TargetAccount lockTargetAccount(long accountId) {
        return db.query("""
                SELECT employee_id,status,initial_password_required FROM fams_system_account WHERE id=? FOR UPDATE
                """, (rs, rowNum) -> new TargetAccount(rs.getObject("employee_id", Long.class), rs.getString("status"),
                rs.getBoolean("initial_password_required")), accountId).stream().findFirst().orElse(null);
    }

    boolean lockEligibleOperator(long accountId, Long employeeId) {
        return !db.queryForList("""
                SELECT e.id FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=? WHERE e.id=? AND e.status='ACTIVE'
                  AND o.status='ACTIVE' AND r.role_code='WAREHOUSE_OPERATOR' FOR UPDATE
                """, Long.class, accountId, employeeId).isEmpty();
    }

    List<Item> lockItems(long receiptId) {
        return db.query("""
                SELECT id,asset_id,version,execution_status,asset_code_snapshot,target_warehouse_id,target_location_id
                FROM fams_inbound_receipt_item WHERE receipt_id=? ORDER BY id FOR UPDATE
                """, (rs, rowNum) -> new Item(rs.getLong("id"), rs.getLong("asset_id"), rs.getLong("version"),
                rs.getString("execution_status"), rs.getString("asset_code_snapshot"),
                Objects.requireNonNull(rs.getObject("target_warehouse_id", Long.class)),
                Objects.requireNonNull(rs.getObject("target_location_id", Long.class))), receiptId);
    }

    long lockAssetVersion(long assetId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT version FROM fams_asset WHERE id=? FOR UPDATE", Long.class, assetId));
    }

    List<Long> lockActiveAssetLinks(long receiptId, Item item) {
        return db.queryForList("""
                SELECT lock_version FROM fams_asset_business_lock WHERE business_type='INBOUND'
                  AND business_id=? AND business_item_id=? AND asset_id=? AND released_at IS NULL FOR UPDATE
                """, Long.class, receiptId, item.id(), item.assetId());
    }

    String username(long accountId) {
        return db.queryForObject("SELECT username FROM fams_system_account WHERE id=?", String.class, accountId);
    }
}
