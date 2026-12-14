package com.fams.requisition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Repository;

/** Locked requisition and receipt facts read throughout physical handover. */
@Repository
@Profile("fams-product")
class RequisitionHandoverRepository {
    record Header(long id, String requestNo, String requestType, String requestStatus, long requestVersion,
            long version, String parameterSnapshotJson, LocalDate expectedReturnDate) {}
    record Allocation(long id, long requestId, long demandId, long assetId, long assetVersionSnapshot,
            long businessLockId, String allocationStatus, long version, String assetSnapshotJson,
            String approvedTargetJson) {}
    record Demand(long version, long categoryId, long categoryVersionSnapshot, String custodyType,
            long targetOrganizationId, long organizationVersionSnapshot, Long targetEmployeeId,
            Long targetDepartmentEmployeeId, long employeeVersionSnapshot, long targetLocationId,
            long locationVersionSnapshot, String targetSnapshotJson) {
        Demand withTarget(String custody, long organization, long organizationVersion, Long employee,
                Long departmentEmployee, long employeeVersion, long location, long locationVersion, String snapshot) {
            return new Demand(version, categoryId, categoryVersionSnapshot, custody, organization, organizationVersion,
                    employee, departmentEmployee, employeeVersion, location, locationVersion, snapshot);
        }
    }
    record Grant(long allocationId, long receiverAccountId, long receiverEmployeeId, long authEpoch,
            long authorizationVersion, long requestVersion, long allocationVersion, LocalDateTime consumedAt) {}
    record BusinessLock(long assetId, long businessId, long businessItemId, String businessType, long lockVersion,
            LocalDateTime releasedAt) {}
    record Owner(long processorAccountId, long ownershipVersion) {}
    record Replay(long id, String payloadSha256, String responseBodyJson) {}

    record Totals(long requested, long pending, long handover, long completed, long cancelled) {}
    record ReceiptFacts(Object deliveredAt, Object receiptDeadlineAt, String destinationText) {}
    record PendingReceipt(long id, long requestId, String requestNo, String assetSnapshotJson,
            long version, ReceiptFacts facts) {}

    private static final String PENDING_SOURCE = """
                FROM fams_requisition_allocation a JOIN fams_requisition_demand d ON d.id=a.demand_id
                JOIN fams_requisition r ON r.id=a.request_id
                JOIN fams_requisition_handover h ON h.allocation_id=a.id
                WHERE COALESCE(a.receipt_target_employee_id,d.target_employee_id,d.target_department_employee_id)=?
                  AND a.allocation_status='DELIVERED_WAITING_RECEIPT'
                  AND r.request_status='WAITING_HANDOVER' AND (? IS NULL OR a.id=?)
                """;
    private static final RowMapper<ReceiptFacts> RECEIPT = (rs, index) -> new ReceiptFacts(
            JdbcUtils.getResultSetValue(rs, rs.findColumn("delivered_at")),
            JdbcUtils.getResultSetValue(rs, rs.findColumn("receipt_deadline_at")),
            rs.getString("destination_text"));
    private static final DataClassRowMapper<Totals> TOTALS = new DataClassRowMapper<>(Totals.class);
    private static final DataClassRowMapper<Header> HEADER = new DataClassRowMapper<>(Header.class);
    private static final DataClassRowMapper<Allocation> ITEM = new DataClassRowMapper<>(Allocation.class);
    private static final DataClassRowMapper<Demand> DEMAND = new DataClassRowMapper<>(Demand.class);
    private static final DataClassRowMapper<Grant> GRANT = new DataClassRowMapper<>(Grant.class);
    private static final DataClassRowMapper<BusinessLock> LOCK = new DataClassRowMapper<>(BusinessLock.class);
    private static final DataClassRowMapper<Owner> OWNER = new DataClassRowMapper<>(Owner.class);
    private static final DataClassRowMapper<Replay> REPLAY = new DataClassRowMapper<>(Replay.class);

    private final JdbcTemplate db;

    RequisitionHandoverRepository(JdbcTemplate db) {
        this.db = db;
    }

    Header lockHeader(long request) {
        return db.query("""
                SELECT id,request_no,request_type,request_status,request_version,version,
                       parameter_snapshot_json,expected_return_date
                FROM fams_requisition WHERE id=? FOR UPDATE
                """, HEADER, request).stream().findFirst().orElse(null);
    }

    Allocation lockAllocation(long request, long allocation) {
        return db.query("""
                SELECT id,request_id,demand_id,asset_id,asset_version_snapshot,business_lock_id,
                       allocation_status,version,asset_snapshot_json,approved_target_json
                FROM fams_requisition_allocation WHERE request_id=? AND id=? FOR UPDATE
                """, ITEM, request, allocation).stream().findFirst().orElse(null);
    }

    Demand lockDemand(long demand) {
        return db.query("""
                SELECT version,category_id,category_version_snapshot,custody_type,target_organization_id,
                       organization_version_snapshot,target_employee_id,target_department_employee_id,
                       employee_version_snapshot,target_location_id,location_version_snapshot,target_snapshot_json
                FROM fams_requisition_demand WHERE id=? FOR UPDATE
                """, DEMAND, demand).stream().findFirst().orElse(null);
    }

    Owner lockOwner(long request) {
        return db.query("""
                SELECT processor_account_id,ownership_version FROM fams_requisition_ownership
                WHERE request_id=? AND archived_at IS NULL FOR UPDATE
                """, OWNER, request).stream().findFirst().orElse(null);
    }

    Grant lockGrant(String tokenHash) {
        return db.query("""
                SELECT allocation_id,receiver_account_id,receiver_employee_id,auth_epoch,authorization_version,
                       request_version,allocation_version,consumed_at
                FROM fams_requisition_receipt_grant WHERE token_hash=? FOR UPDATE
                """, GRANT, tokenHash).stream().findFirst().orElse(null);
    }

    BusinessLock lockAssetLink(long lockId) {
        return db.query("""
                SELECT asset_id,business_id,business_item_id,business_type,lock_version,released_at
                FROM fams_asset_business_lock WHERE id=? FOR UPDATE
                """, LOCK, lockId).stream().findFirst().orElse(null);
    }

    Long lockAssetLinkVersion(long lockId) {
        return db.queryForList("SELECT lock_version FROM fams_asset_business_lock WHERE id=? FOR UPDATE",
                Long.class, lockId).stream().findFirst().orElse(null);
    }

    boolean hasApprovedDecision(long request, long requestVersion) {
        return !db.queryForList("""
                SELECT id FROM fams_requisition_decision
                WHERE request_id=? AND request_version=? AND decision_result='APPROVED'
                """, Long.class, request, requestVersion).isEmpty();
    }

    Replay lockReplay(long actorId, String operation, String key) {
        return db.query("""
                SELECT id,payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=? FOR UPDATE
                """, REPLAY, actorId, operation, key).stream().findFirst().orElse(null);
    }
    long countPendingReceipts(long employeeId, Long allocationId) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) " + PENDING_SOURCE,
                Long.class, employeeId, allocationId, allocationId));
    }

    List<PendingReceipt> pendingReceipts(long employeeId, Long allocationId, int size, long offset) {
        return db.query("""
                SELECT a.id,a.request_id,r.request_no,a.asset_snapshot_json,a.version,
                       h.delivered_at,h.receipt_deadline_at,h.destination_text
                """ + PENDING_SOURCE + " ORDER BY a.id LIMIT ? OFFSET ?",
                (rs, index) -> new PendingReceipt(rs.getLong("id"), rs.getLong("request_id"),
                        rs.getString("request_no"), rs.getString("asset_snapshot_json"), rs.getLong("version"),
                        RECEIPT.mapRow(rs, index)), employeeId, allocationId, allocationId, size, offset);
    }

    List<ReceiptFacts> receiptFacts(long allocationId) {
        return db.query("""
                SELECT delivered_at,receipt_deadline_at,destination_text
                FROM fams_requisition_handover WHERE allocation_id=?
                """, RECEIPT, allocationId);
    }

    Totals totals(long request) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT SUM(requested_quantity) requested,SUM(pending_allocation_quantity) pending,
                       SUM(pending_handover_quantity) handover,SUM(completed_quantity) completed,
                       SUM(cancelled_quantity) cancelled
                FROM fams_requisition_demand WHERE request_id=?
                """, TOTALS, request));
    }

    Long receiverAccount(long employeeId) {
        return db.queryForList("""
                SELECT id FROM fams_system_account WHERE employee_id=? AND status='ENABLED'
                """, Long.class, employeeId).stream().findFirst().orElse(null);
    }

}
