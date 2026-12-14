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

    record ReceiptItem(long id, long assetId, long assetVersionSnapshot, long targetWarehouseId,
            long warehouseVersionSnapshot, long targetLocationId, long locationVersionSnapshot,
            String executionStatus, String assetCodeSnapshot, String assetNameSnapshot, String warehouseCodeSnapshot,
            String warehouseNameSnapshot, String locationCodeSnapshot, String locationNameSnapshot) {}
    record ItemLock(long assetId, long businessId, long businessItemId, long lockVersion, LocalDateTime acquiredAt) {}
    record ItemAcceptance(long id, long receiptItemId, long assetId, long acceptedByAccountId,
            long receiptVersionBefore, long assetVersionBefore, long assetVersionAfter, long lockVersion,
            long storageWarehouseId, long warehouseVersionAtAcceptance, long storageLocationId,
            long locationVersionAtAcceptance, String acceptedByUsernameSnapshot, String observedAssetCode,
            String notes, LocalDateTime acceptedAt, LocalDate businessDate) {}
    record ReceiptDecision(long id, long receiptVersionBefore, long decidedByAccountId, String decisionResult,
            String decidedByUsernameSnapshot, String commentText, LocalDateTime decidedAt) {}
    record DecisionScope(long receiptItemId, long approvedAssetId, long approvedAssetVersion, long approvedWarehouseId,
            long approvedWarehouseVersion, long approvedLocationId, long approvedLocationVersion) {}
    record ReceiptOwner(long processorAccountId, long ownershipVersion, String processorUsernameSnapshot,
            LocalDateTime acquiredAt, LocalDateTime archivedAt) {}
    record AcceptedAssetRow(long version, long storageWarehouseId, long currentLocationId, String assetCode,
            String lifecycleStatus, String exceptionStatus, String cardStage, LocalDate inboundBusinessDate) {}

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
    record SubmittedItem(long receiptId, long assetId) {}
    record SubmittedReceipt(long version, String receiptStatus) {}
    record SubmittedAssetLine(String assetCode, long assetVersion, String cardStage,
            String executionStatus, boolean accepted) {}
    record Replacement(String sourceId, long assetId, long originalAssetId, long repairId, long roundId) {}

    private static final String RECEIPT_ITEM_COLUMNS = """
            SELECT id, asset_id, asset_version_snapshot, target_warehouse_id, warehouse_version_snapshot,
                   target_location_id, location_version_snapshot, execution_status, asset_code_snapshot,
                   asset_name_snapshot, warehouse_code_snapshot, warehouse_name_snapshot,
                   location_code_snapshot, location_name_snapshot
            FROM fams_inbound_receipt_item
            """;

    private static final String LINE_COLUMNS = """
            SELECT id,asset_id,asset_version_snapshot,execution_status,target_warehouse_id,
                   warehouse_version_snapshot,target_location_id,location_version_snapshot
            FROM fams_inbound_receipt_item
            """;

    private static final DataClassRowMapper<Header> HEADER = new DataClassRowMapper<>(Header.class);
    private static final DataClassRowMapper<ReceiptHeader> RECEIPT_HEADER =
            new DataClassRowMapper<>(ReceiptHeader.class);
    private static final DataClassRowMapper<ReceiptItem> RECEIPT_ITEM =
            new DataClassRowMapper<>(ReceiptItem.class);
    private static final DataClassRowMapper<ItemLock> ITEM_LOCK =
            new DataClassRowMapper<>(ItemLock.class);
    private static final DataClassRowMapper<ItemAcceptance> ITEM_ACCEPTANCE =
            new DataClassRowMapper<>(ItemAcceptance.class);
    private static final DataClassRowMapper<ReceiptDecision> RECEIPT_DECISION =
            new DataClassRowMapper<>(ReceiptDecision.class);
    private static final DataClassRowMapper<DecisionScope> DECISION_SCOPE =
            new DataClassRowMapper<>(DecisionScope.class);
    private static final DataClassRowMapper<ReceiptOwner> RECEIPT_OWNER =
            new DataClassRowMapper<>(ReceiptOwner.class);
    private static final DataClassRowMapper<AcceptedAssetRow> ACCEPTED_ASSET =
            new DataClassRowMapper<>(AcceptedAssetRow.class);
    private static final DataClassRowMapper<Line> LINE = new DataClassRowMapper<>(Line.class);
    private static final DataClassRowMapper<Approval> APPROVAL = new DataClassRowMapper<>(Approval.class);
    private static final DataClassRowMapper<Owner> OWNER = new DataClassRowMapper<>(Owner.class);
    private static final DataClassRowMapper<AssetLock> LOCK = new DataClassRowMapper<>(AssetLock.class);
    private static final DataClassRowMapper<ReceiptReplay> REPLAY = new DataClassRowMapper<>(ReceiptReplay.class);

    private static final DataClassRowMapper<Parameters> PARAMETERS = new DataClassRowMapper<>(Parameters.class);
    private static final DataClassRowMapper<DraftAsset> ASSET = new DataClassRowMapper<>(DraftAsset.class);
    private static final DataClassRowMapper<Warehouse> WAREHOUSE = new DataClassRowMapper<>(Warehouse.class);
    private static final DataClassRowMapper<Location> LOCATION = new DataClassRowMapper<>(Location.class);
    private static final DataClassRowMapper<SubmittedItem> SUBMITTED_ITEM =
            new DataClassRowMapper<>(SubmittedItem.class);
    private static final DataClassRowMapper<SubmittedReceipt> SUBMITTED_RECEIPT =
            new DataClassRowMapper<>(SubmittedReceipt.class);
    private static final DataClassRowMapper<SubmittedAssetLine> SUBMITTED_ASSET_LINE =
            new DataClassRowMapper<>(SubmittedAssetLine.class);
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

    String parameterSnapshot(long parameterVersionId) {
        return db.queryForList("""
                SELECT snapshot_json FROM fams_business_parameter_version WHERE id=?
                """, String.class, parameterVersionId).stream().findFirst().orElse(null);
    }

    List<Long> replacementReceiptCandidates(String source) {
        return db.queryForList("""
                SELECT o.receipt_id
                FROM fams_inbound_factory_replacement_origin o
                JOIN fams_inbound_receipt r ON r.id=o.receipt_id
                WHERE o.source_id=?
                ORDER BY (r.receipt_status='COMPLETED') DESC,
                         (r.receipt_status NOT IN ('DRAFT','CANCELLED','REJECTED')) DESC,o.receipt_id DESC
                """, Long.class, source);
    }

    SubmittedItem findSubmittedItem(String receiptNumber, String assetCode) {
        return db.query("""
                SELECT r.id AS receipt_id,i.asset_id
                FROM fams_inbound_receipt r
                JOIN fams_inbound_receipt_item i ON i.receipt_id=r.id
                JOIN fams_asset a ON a.id=i.asset_id
                WHERE r.receipt_no=? AND r.submitted_at IS NOT NULL AND a.asset_code=? LIMIT 1 FOR SHARE
                """, SUBMITTED_ITEM, receiptNumber, assetCode).stream().findFirst().orElse(null);
    }

    SubmittedReceipt lockSubmittedReceipt(long receiptId) {
        return db.query("""
                SELECT version,receipt_status FROM fams_inbound_receipt
                WHERE id=? AND submitted_at IS NOT NULL FOR UPDATE
                """, SUBMITTED_RECEIPT, receiptId).stream().findFirst().orElse(null);
    }

    List<SubmittedAssetLine> lockSubmittedAssetLines(long receiptId, long assetId) {
        return db.query("""
                SELECT a.asset_code,a.version AS asset_version,a.card_stage,i.execution_status,
                       EXISTS(SELECT 1 FROM fams_inbound_acceptance x
                              WHERE x.receipt_item_id=i.id AND x.asset_id=a.id) AS accepted
                FROM fams_inbound_receipt_item i JOIN fams_asset a ON a.id=i.asset_id
                WHERE i.receipt_id=? AND i.asset_id=? FOR UPDATE
                """, SUBMITTED_ASSET_LINE, receiptId, assetId);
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

    List<ReceiptItem> receiptItems(long receiptId) {
        return db.query(RECEIPT_ITEM_COLUMNS + " WHERE receipt_id=? ORDER BY id", RECEIPT_ITEM, receiptId);
    }

    ReceiptItem receiptItem(long itemId) {
        return db.query(RECEIPT_ITEM_COLUMNS + " WHERE id=?", RECEIPT_ITEM, itemId)
                .stream().findFirst().orElse(null);
    }

    ItemLock latestItemLock(long itemId) {
        return db.query("""
                SELECT asset_id, business_id, business_item_id, lock_version, acquired_at
                FROM fams_asset_business_lock
                WHERE business_type='INBOUND' AND business_item_id=? ORDER BY id DESC LIMIT 1
                """, ITEM_LOCK, itemId).stream().findFirst().orElse(null);
    }

    ItemAcceptance itemAcceptance(long itemId) {
        return db.query("""
                SELECT id, receipt_item_id, asset_id, accepted_by_account_id, receipt_version_before,
                       asset_version_before, asset_version_after, lock_version, storage_warehouse_id,
                       warehouse_version_at_acceptance, storage_location_id, location_version_at_acceptance,
                       accepted_by_username_snapshot, observed_asset_code, notes, accepted_at, business_date
                FROM fams_inbound_acceptance
                WHERE receipt_item_id=?
                """, ITEM_ACCEPTANCE, itemId).stream().findFirst().orElse(null);
    }

    ReceiptDecision receiptDecision(long receiptId) {
        return db.query("""
                SELECT id, receipt_version_before, decided_by_account_id, decision_result,
                       decided_by_username_snapshot, comment_text, decided_at
                FROM fams_inbound_decision
                WHERE receipt_id=?
                """, RECEIPT_DECISION, receiptId).stream().findFirst().orElse(null);
    }

    List<DecisionScope> decisionScope(long decisionId) {
        return db.query("""
                SELECT receipt_item_id, approved_asset_id, approved_asset_version, approved_warehouse_id,
                       approved_warehouse_version, approved_location_id, approved_location_version
                FROM fams_inbound_approval_scope_item
                WHERE decision_id=? ORDER BY receipt_item_id
                """, DECISION_SCOPE, decisionId);
    }

    ReceiptOwner latestReceiptOwner(long receiptId) {
        return db.query("""
                SELECT processor_account_id, ownership_version, processor_username_snapshot, acquired_at,
                       archived_at
                FROM fams_inbound_processing_ownership
                WHERE receipt_id=? ORDER BY id DESC LIMIT 1
                """, RECEIPT_OWNER, receiptId).stream().findFirst().orElse(null);
    }

    AcceptedAssetRow acceptedAsset(long assetId) {
        return db.query("""
                SELECT version, storage_warehouse_id, current_location_id, asset_code, lifecycle_status,
                       exception_status, card_stage, inbound_business_date
                FROM fams_asset
                WHERE id=?
                """, ACCEPTED_ASSET, assetId).stream().findFirst().orElse(null);
    }

    long warehouseVersion(long warehouseId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT version FROM fams_warehouse WHERE id=?", Long.class, warehouseId));
    }

    long locationVersion(long locationId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT version FROM fams_location WHERE id=?", Long.class, locationId));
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
