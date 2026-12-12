package com.fams.loan;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Repository
@Profile("fams-product")
class AssetReturnRepository {
    private static final String RETURNS = """
            SELECT id,asset_id,loan_id,asset_version,responsible_employee_id,using_organization_id,proposed_by,
                   reason,return_status,decided_by,decision_reason,processor_account_id,inspection_result,
                   inspection_reason,warehouse_id,location_id,parameter_snapshot_json,created_at,decided_at,
                   completed_at,version,ownership_version
            FROM fams_asset_return
            """;
    private static final String RETURN_SCOPE =
            "(? OR responsible_employee_id=? OR (? AND using_organization_id=?))";
    private static final String ELIGIBLE = """
            FROM fams_asset a WHERE a.card_stage='ACTIVE' AND a.exception_status='NORMAL'
              AND (? IS NULL OR a.id=?)
              AND a.lifecycle_status IN ('IN_USE','BORROWED')
              AND (? OR COALESCE(a.responsible_employee_id,a.department_responsible_employee_id)=?
                   OR (? AND a.using_organization_id=?))
              AND NOT EXISTS (SELECT 1 FROM fams_asset_business_lock b WHERE b.asset_id=a.id AND b.released_at IS NULL)
            """;
    private static final String FOLLOWUPS = """
            SELECT id,return_id,asset_id,loan_id,business_type,followup_status,processor_account_id,reason,
                   created_at,version,linked_repair_id,last_repair_id,repair_status
            FROM fams_return_followup
            """;

    private static final String REPAIR_FOLLOWUP_SCOPE = "business_type='REPAIR'";
    private static final DataClassRowMapper<RepairSourceRow> REPAIR_SOURCE = new DataClassRowMapper<>(RepairSourceRow.class);

    private static final DataClassRowMapper<ReturnRow> RETURN = new DataClassRowMapper<>(ReturnRow.class);
    private static final DataClassRowMapper<AssetState> ASSET = new DataClassRowMapper<>(AssetState.class);
    private static final DataClassRowMapper<WarehouseTarget> WAREHOUSE = new DataClassRowMapper<>(WarehouseTarget.class);
    private static final DataClassRowMapper<LocationTarget> LOCATION = new DataClassRowMapper<>(LocationTarget.class);
    private static final DataClassRowMapper<FollowupRow> FOLLOWUP = new DataClassRowMapper<>(FollowupRow.class);
    private static final DataClassRowMapper<FollowupLink> LINK = new DataClassRowMapper<>(FollowupLink.class);
    private static final DataClassRowMapper<Receipt> RECEIPT = new DataClassRowMapper<>(Receipt.class);

    private static final DataClassRowMapper<ProcessorAccount> PROCESSOR = new DataClassRowMapper<>(ProcessorAccount.class);

    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;

    AssetReturnRepository(JdbcTemplate db) {
        this.db = db;
        this.named = new NamedParameterJdbcTemplate(db);
    }

    List<ReturnRow> list(boolean global, long employee, boolean departmentManager, long organization, int limit, int offset) {
        return db.query(RETURNS + "WHERE " + RETURN_SCOPE + " ORDER BY id DESC LIMIT ? OFFSET ?",
                RETURN, global, employee, departmentManager, organization, limit, offset);
    }

    long count(boolean global, long employee, boolean departmentManager, long organization) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) FROM fams_asset_return WHERE " + RETURN_SCOPE,
                Long.class, global, employee, departmentManager, organization), "RETURN_COUNT_MISSING");
    }

    List<FollowupLink> lossLinks(List<Long> returnIds) {
        return named.query("SELECT id,return_id FROM fams_return_followup WHERE business_type='LOST_REPORT'"
                + " AND return_id IN (:ids)", Map.of("ids", returnIds), LINK);
    }

    Map<String, String> recoveryStatuses(List<String> returnIds) {
        if (returnIds.isEmpty()) { return Map.of(); }
        var statuses = new java.util.HashMap<String, String>();
        named.query("SELECT id,return_status FROM fams_asset_return WHERE id IN (:ids)",
                Map.of("ids", returnIds.stream().map(Long::valueOf).toList()), row -> {
                    statuses.put(row.getString("id"), row.getString("return_status"));
                });
        return statuses;
    }

    List<LoanViews.ReturnCatalogChoice> catalog(String kind, int limit, int offset) {
        return switch (kind) {
            case "warehouse" -> db.query("""
                    SELECT id,name,version FROM fams_warehouse WHERE status='ACTIVE' ORDER BY id LIMIT ? OFFSET ?
                    """, (row, index) -> new LoanViews.WarehouseChoice(row.getString("id"), row.getString("name"),
                            row.getLong("version")), limit, offset);
            case "location" -> db.query("""
                    SELECT l.id,l.name,l.version,l.warehouse_id FROM fams_location l JOIN fams_warehouse w
                      ON w.id=l.warehouse_id WHERE l.status='ACTIVE' AND w.status='ACTIVE' AND l.location_type='BIN'
                    ORDER BY id LIMIT ? OFFSET ?
                    """, (row, index) -> new LoanViews.LocationChoice(row.getString("id"), row.getString("name"),
                            row.getLong("version"), row.getString("warehouse_id")), limit, offset);
            default -> throw new LoanFailure("RETURN_CATALOG_NOT_FOUND", 404);
        };
    }

    List<LoanViews.ReturnAssetChoice> eligible(boolean administrator, long employee, boolean departmentManager,
            long organization, Long assetId, int limit, long offset) {
        return db.query("SELECT a.id,a.asset_code,a.name,a.version,a.lifecycle_status " + ELIGIBLE
                        + "ORDER BY a.id DESC LIMIT ? OFFSET ?",
                (row, index) -> new LoanViews.ReturnAssetChoice(row.getString("id"), row.getString("asset_code"),
                        row.getString("name"), row.getLong("version"), row.getString("lifecycle_status")),
                assetId, assetId, administrator, employee, departmentManager, organization, limit, offset);
    }

    long countEligible(boolean administrator, long employee, boolean departmentManager, long organization, Long assetId) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) " + ELIGIBLE,
                Long.class, assetId, assetId, administrator, employee, departmentManager, organization), "RETURN_COUNT_MISSING");
    }

    ReturnRow lockReturn(long id) {
        return required(db.query(RETURNS + "WHERE id=? FOR UPDATE", RETURN, id));
    }

    LoanViews.ReturnAsset asset(long id) {
        return required(db.query("""
                SELECT id,asset_code,name,version,lifecycle_status,exception_status FROM fams_asset WHERE id=?
                """, (row, index) -> new LoanViews.ReturnAsset(row.getString("id"), row.getString("asset_code"),
                        row.getString("name"), row.getLong("version"), row.getString("lifecycle_status"),
                        row.getString("exception_status")), id));
    }

    AssetState lockAsset(long id) {
        return required(db.query("""
                SELECT using_organization_id,custody_type,responsible_employee_id,department_responsible_employee_id,
                       lifecycle_status,exception_status,card_stage,parameter_version_id,version,asset_code
                FROM fams_asset WHERE id=? FOR UPDATE
                """, ASSET, id));
    }

    List<Long> lockOpenLoanIds(long assetId) {
        return db.queryForList("SELECT id FROM fams_loan WHERE asset_id=? AND relation_status='OPEN' FOR UPDATE",
                Long.class, assetId);
    }

    String parameters(Long versionId) {
        return required(db.queryForList("SELECT snapshot_json FROM fams_business_parameter_version WHERE id=?",
                String.class, versionId));
    }

    List<FollowupRow> followups(long returnId) {
        return db.query(FOLLOWUPS + "WHERE return_id=?", FOLLOWUP, returnId);
    }

    FollowupRow lockMissingFollowup(long returnId) {
        return required(db.query(FOLLOWUPS + "WHERE return_id=? AND business_type='LOST_REPORT' FOR UPDATE",
                FOLLOWUP, returnId));
    }

    long lockAcceptedMissingProcessor(long followupId, long assetId) {
        return required(db.queryForList("""
                SELECT processor_account_id FROM fams_return_followup WHERE id=? AND business_type='LOST_REPORT'
                  AND followup_status='ACCEPTED' AND asset_id=? FOR UPDATE
                """, Long.class, followupId, assetId));
    }

    Long returnLockVersion(long assetId, long returnId) {
        return db.queryForList("SELECT lock_version FROM fams_asset_business_lock WHERE asset_id=?"
                + " AND business_type='ASSET_RETURN' AND business_id=? AND released_at IS NULL",
                Long.class, assetId, returnId).stream().findFirst().orElse(null);
    }

    long lockVersion(long assetId, String type, long businessId) {
        return required(db.queryForList("SELECT lock_version FROM fams_asset_business_lock"
                + " WHERE asset_id=? AND business_type=? AND business_id=? AND released_at IS NULL FOR UPDATE",
                Long.class, assetId, type, businessId));
    }

    WarehouseTarget lockWarehouse(long id) {
        return required(db.query("SELECT status,version FROM fams_warehouse WHERE id=? FOR UPDATE", WAREHOUSE, id));
    }

    LocationTarget lockLocation(long id) {
        return required(db.query("SELECT status,warehouse_id,location_type,version FROM fams_location WHERE id=? FOR UPDATE",
                LOCATION, id));
    }

    Receipt lockReceipt(long accountId, String operation, String key, Timestamp now) {
        return db.query("SELECT payload_sha256,response_body_json FROM fams_idempotency_record WHERE actor_account_id=?"
                + " AND operation_id=? AND idempotency_key=? AND expires_at>? FOR UPDATE",
                RECEIPT, accountId, operation, key, now).stream().findFirst().orElse(null);
    }

    List<LoanViews.Operator> reassignmentProcessors(long currentOwner) {
        return db.query("""
                SELECT a.id,e.name FROM fams_system_account a
                JOIN fams_employee e ON e.id=a.employee_id JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=a.id
                WHERE a.status='ENABLED' AND a.initial_password_required=FALSE AND e.status='ACTIVE'
                  AND o.status='ACTIVE' AND r.role_code='WAREHOUSE_OPERATOR' AND a.id<>? ORDER BY a.id
                """, (row, index) -> new LoanViews.Operator(row.getString("id"), row.getString("name")), currentOwner);
    }

    ProcessorAccount lockProcessor(long accountId) {
        return db.query("SELECT employee_id,status,initial_password_required FROM fams_system_account WHERE id=? FOR UPDATE",
                PROCESSOR, accountId).stream().findFirst().orElse(null);
    }

    boolean lockEligibleProcessor(long accountId, long employeeId) {
        return !db.queryForList("""
                SELECT e.id FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=?
                WHERE e.id=? AND e.status='ACTIVE' AND o.status='ACTIVE'
                  AND r.role_code='WAREHOUSE_OPERATOR' FOR UPDATE
                """, Long.class, accountId, employeeId).isEmpty();
    }

    List<Long> lockReassignmentVersions(long returnId, long assetId) {
        return db.queryForList("""
                SELECT lock_version FROM fams_asset_business_lock
                WHERE business_type='ASSET_RETURN' AND business_id=? AND business_item_id=?
                  AND asset_id=? AND released_at IS NULL FOR UPDATE
                """, Long.class, returnId, returnId, assetId);
    }

    Receipt lockReassignmentReceipt(long accountId, String operation, String key, boolean checkExpiry) {
        return db.query("SELECT payload_sha256,response_body_json FROM fams_idempotency_record"
                + " WHERE actor_account_id=? AND operation_id=? AND idempotency_key=?"
                + (checkExpiry ? " AND expires_at>CURRENT_TIMESTAMP(3)" : "") + " FOR UPDATE",
                RECEIPT, accountId, operation, key).stream().findFirst().orElse(null);
    }

    List<FollowupRow> repairFollowups(int limit, long offset) {
        return db.query(FOLLOWUPS + "WHERE " + REPAIR_FOLLOWUP_SCOPE + " ORDER BY id DESC LIMIT ? OFFSET ?",
                FOLLOWUP, limit, offset);
    }

    long countRepairFollowups() {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_return_followup WHERE " + REPAIR_FOLLOWUP_SCOPE, Long.class));
    }

    RepairSourceRow lockRepairSource(long followupId) {
        return db.query("""
                SELECT f.version,f.return_id,f.asset_id,f.loan_id,f.processor_account_id,f.reason,
                       f.business_type,f.followup_status,f.linked_repair_id,r.return_status,r.inspection_result,
                       r.completed_at,r.warehouse_id,r.location_id,r.parameter_snapshot_json
                FROM fams_return_followup f JOIN fams_asset_return r ON r.id=f.return_id
                WHERE f.id=? FOR UPDATE
                """, REPAIR_SOURCE, followupId).stream().findFirst().orElse(null);
    }

    List<Long> lockRepairSourceVersions(long assetId, long followupId) {
        return db.queryForList("""
                SELECT lock_version FROM fams_asset_business_lock WHERE asset_id=? AND business_type='RETURN_REPAIR'
                  AND business_id=? AND business_item_id=? AND released_at IS NULL FOR UPDATE
                """, Long.class, assetId, followupId, followupId);
    }

    Long lockLinkedRepairAsset(long followupId, long repairId) {
        return db.queryForList("""
                SELECT asset_id FROM fams_return_followup WHERE id=? AND business_type='REPAIR'
                  AND linked_repair_id=? AND followup_status='ACCEPTED' FOR UPDATE
                """, Long.class, followupId, repairId).stream().findFirst().orElse(null);
    }

    private static <T> T required(List<T> rows) {
        if (rows.isEmpty()) {
            throw new LoanFailure("RETURN_NOT_FOUND", 404);
        }
        return rows.getFirst();
    }

    record ReturnRow(long id, long assetId, Long loanId, long assetVersion, long responsibleEmployeeId,
            long usingOrganizationId, long proposedBy, String reason, String returnStatus, Long decidedBy,
            String decisionReason, Long processorAccountId, String inspectionResult, String inspectionReason,
            Long warehouseId, Long locationId, String parameterSnapshotJson, LocalDateTime createdAt,
            LocalDateTime decidedAt, LocalDateTime completedAt, long version, long ownershipVersion) {}

    record FollowupRow(long id, long returnId, long assetId, Long loanId, String businessType, String followupStatus,
            long processorAccountId, String reason, LocalDateTime createdAt, long version,
            Long linkedRepairId, Long lastRepairId, String repairStatus) {}

    record RepairSourceRow(long version, long returnId, long assetId, Long loanId, long processorAccountId,
            String reason, String businessType, String followupStatus, Long linkedRepairId, String returnStatus,
            String inspectionResult, LocalDateTime completedAt, Long warehouseId, Long locationId,
            String parameterSnapshotJson) {}

    record FollowupLink(long id, long returnId) {}

    record AssetState(Long usingOrganizationId, String custodyType, Long responsibleEmployeeId,
            Long departmentResponsibleEmployeeId, String lifecycleStatus, String exceptionStatus,
            String cardStage, Long parameterVersionId, long version, String assetCode) {
        Long owner() {
            return "PERSONAL".equals(custodyType) ? responsibleEmployeeId : departmentResponsibleEmployeeId;
        }
    }

    record ProcessorAccount(long employeeId, String status, Boolean initialPasswordRequired) {}

    record WarehouseTarget(String status, long version) {}

    record LocationTarget(String status, Long warehouseId, String locationType, long version) {}

    record Receipt(String payloadSha256, String responseBodyJson) {}
}
