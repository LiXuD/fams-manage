package com.fams.inbound;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Projections used to validate receipt transitions under their owning transaction. */
@Repository
@Profile("fams-product")
class InboundTransitionRepository {
    record Header(long creatorAccountId, long version, String receiptStatus, LocalDate businessDate,
            String notes, long parameterVersionId, String timezoneSnapshot, long adminDecisionDeadlineWorkdays,
            long warehouseClaimDeadlineWorkdays, long warehouseFirstExecutionDeadlineWorkdays) {}

    record ReceiptHeader(long id, String receiptNo, String receiptStatus, LocalDate businessDate,
            long creatorAccountId, String creatorUsernameSnapshot, LocalDateTime createdAt, long version,
            long parameterVersionId, String timezoneSnapshot, long adminDecisionDeadlineWorkdays,
            long warehouseClaimDeadlineWorkdays, long warehouseFirstExecutionDeadlineWorkdays,
            LocalDateTime submittedAt, LocalDateTime adminDecisionDueAt, LocalDateTime warehouseClaimDueAt,
            LocalDateTime warehouseFirstExecutionDueAt, LocalDateTime cancelledAt, LocalDateTime completedAt,
            String notes, String cancellationReason) {}

    record Line(long id, long assetId, long assetVersionSnapshot, String executionStatus,
            long targetWarehouseId, long warehouseVersionSnapshot, long targetLocationId, long locationVersionSnapshot) {}

    record Approval(long approvedAssetId, long approvedWarehouseId, long approvedWarehouseVersion,
            long approvedLocationId, long approvedLocationVersion) {}

    record Owner(long id, long processorAccountId) {}
    record AssetLock(long id, long lockVersion) {}
    record ReceiptReplay(String payloadSha256, String responseBodyJson) {}

    record Parameters(long id, String snapshotJson) {}
    record DraftAsset(long id, long version, long creatorAccountId, String cardStage, String lifecycleStatus,
            String exceptionStatus, String assetCode, String name, Long categoryId, String model, String unit,
            Long owningOrganizationId) {}
    record Warehouse(long id, long version, String status, String code, String name) {}
    record Location(long id, long version, String status, String code, String name, Long warehouseId) {}
    record Replacement(String sourceId, long assetId, long originalAssetId, long repairId, long roundId) {}

    private static final String LINE_COLUMNS = """
            SELECT id,asset_id,asset_version_snapshot,execution_status,target_warehouse_id,
                   warehouse_version_snapshot,target_location_id,location_version_snapshot
            FROM fams_inbound_receipt_item
            """;

    private static final DataClassRowMapper<Header> HEADER = new DataClassRowMapper<>(Header.class);
    private static final DataClassRowMapper<ReceiptHeader> RECEIPT_HEADER =
            new DataClassRowMapper<>(ReceiptHeader.class);
    private static final DataClassRowMapper<Line> LINE = new DataClassRowMapper<>(Line.class);
    private static final DataClassRowMapper<Approval> APPROVAL = new DataClassRowMapper<>(Approval.class);
    private static final DataClassRowMapper<Owner> OWNER = new DataClassRowMapper<>(Owner.class);
    private static final DataClassRowMapper<AssetLock> LOCK = new DataClassRowMapper<>(AssetLock.class);
    private static final DataClassRowMapper<ReceiptReplay> REPLAY = new DataClassRowMapper<>(ReceiptReplay.class);

    private static final DataClassRowMapper<Parameters> PARAMETERS = new DataClassRowMapper<>(Parameters.class);
    private static final DataClassRowMapper<DraftAsset> ASSET = new DataClassRowMapper<>(DraftAsset.class);
    private static final DataClassRowMapper<Warehouse> WAREHOUSE = new DataClassRowMapper<>(Warehouse.class);
    private static final DataClassRowMapper<Location> LOCATION = new DataClassRowMapper<>(Location.class);
    private static final DataClassRowMapper<Replacement> REPLACEMENT = new DataClassRowMapper<>(Replacement.class);

    private final JdbcTemplate db;

    InboundTransitionRepository(JdbcTemplate db) {
        this.db = db;
    }

    Parameters currentParameters() {
        return db.query("""
                SELECT v.id,v.snapshot_json FROM fams_business_parameter_state s
                JOIN fams_business_parameter_version v ON v.id=s.current_version_id WHERE s.singleton_id=1
                """, PARAMETERS).stream().findFirst().orElse(null);
    }

    DraftAsset lockDraftAsset(long id) {
        return db.query("""
                SELECT id,version,creator_account_id,card_stage,lifecycle_status,exception_status,asset_code,
                       name,category_id,model,unit,owning_organization_id
                FROM fams_asset WHERE id=? FOR UPDATE
                """, ASSET, id).stream().findFirst().orElse(null);
    }

    boolean hasActiveAssetLink(long assetId) {
        return !db.queryForList("""
                SELECT id FROM fams_asset_business_lock WHERE asset_id=? AND released_at IS NULL
                """, Long.class, assetId).isEmpty();
    }

    Warehouse lockWarehouse(long warehouseId) {
        return db.query("SELECT id,version,status,code,name FROM fams_warehouse WHERE id=? FOR UPDATE",
                WAREHOUSE, warehouseId).stream().findFirst().orElse(null);
    }

    Location lockLocation(long locationId) {
        return db.query("SELECT id,version,status,warehouse_id,code,name FROM fams_location WHERE id=? FOR UPDATE",
                LOCATION, locationId).stream().findFirst().orElse(null);
    }

    Replacement replacementByAsset(long assetId) {
        return db.query("""
                SELECT source_id,asset_id,original_asset_id,repair_id,round_id
                FROM fams_inbound_factory_replacement_origin WHERE asset_id=? ORDER BY receipt_id DESC LIMIT 1
                """, REPLACEMENT, assetId).stream().findFirst().orElse(null);
    }

    Replacement replacementByReceipt(long receiptId) {
        return db.query("""
                SELECT source_id,asset_id,original_asset_id,repair_id,round_id
                FROM fams_inbound_factory_replacement_origin WHERE receipt_id=?
                """, REPLACEMENT, receiptId).stream().findFirst().orElse(null);
    }

    Long replacementAsset(long receiptId) {
        return db.queryForList("""
                SELECT asset_id FROM fams_inbound_factory_replacement_origin WHERE receipt_id=?
                """, Long.class, receiptId).stream().findFirst().orElse(null);
    }

    ReceiptHeader receiptHeader(long id) {
        return db.query("""
                SELECT id,receipt_no,receipt_status,business_date,creator_account_id,creator_username_snapshot,
                       created_at,version,parameter_version_id,timezone_snapshot,admin_decision_deadline_workdays,
                       warehouse_claim_deadline_workdays,warehouse_first_execution_deadline_workdays,
                       submitted_at,admin_decision_due_at,warehouse_claim_due_at,warehouse_first_execution_due_at,
                       cancelled_at,completed_at,notes,cancellation_reason
                FROM fams_inbound_receipt WHERE id=?
                """, RECEIPT_HEADER, id).stream().findFirst().orElse(null);
    }

    Header lockHeader(long id) {
        return db.query("""
                SELECT creator_account_id,version,receipt_status,business_date,notes,parameter_version_id,
                       timezone_snapshot,admin_decision_deadline_workdays,warehouse_claim_deadline_workdays,
                       warehouse_first_execution_deadline_workdays
                FROM fams_inbound_receipt WHERE id=? FOR UPDATE
                """, HEADER, id).stream().findFirst().orElse(null);
    }

    List<Line> lines(long receiptId) {
        return db.query(LINE_COLUMNS + " WHERE receipt_id=? ORDER BY id", LINE, receiptId);
    }

    Line lockLine(long receiptId, long itemId) {
        return db.query(LINE_COLUMNS + " WHERE id=? AND receipt_id=? FOR UPDATE", LINE, itemId, receiptId)
                .stream().findFirst().orElse(null);
    }

    Owner lockOwner(long receiptId) {
        return db.query("""
                SELECT id,processor_account_id FROM fams_inbound_processing_ownership
                WHERE receipt_id=? AND archived_at IS NULL FOR UPDATE
                """, OWNER, receiptId).stream().findFirst().orElse(null);
    }

    Approval approval(long receiptId, long itemId) {
        return db.query("""
                SELECT s.approved_asset_id,s.approved_warehouse_id,s.approved_warehouse_version,
                       s.approved_location_id,s.approved_location_version
                FROM fams_inbound_approval_scope_item s JOIN fams_inbound_decision d ON d.id=s.decision_id
                WHERE d.receipt_id=? AND d.decision_result='APPROVED' AND s.receipt_item_id=?
                """, APPROVAL, receiptId, itemId).stream().findFirst().orElse(null);
    }

    AssetLock lockAssetLink(long assetId, long receiptId, long itemId) {
        return db.query("""
                SELECT id,lock_version FROM fams_asset_business_lock
                WHERE asset_id=? AND business_type='INBOUND' AND business_id=? AND business_item_id=?
                  AND released_at IS NULL FOR UPDATE
                """, LOCK, assetId, receiptId, itemId).stream().findFirst().orElse(null);
    }

    ReceiptReplay lockReplay(long actorId, String operation, String key) {
        db.queryForObject("SELECT id FROM fams_system_account WHERE id=? FOR UPDATE", Long.class, actorId);
        return db.query("""
                SELECT payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=? FOR UPDATE
                """, REPLAY, actorId, operation, key).stream().findFirst().orElse(null);
    }

    long receiptVersion(long receiptId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT version FROM fams_inbound_receipt WHERE id=?", Long.class, receiptId));
    }
}
