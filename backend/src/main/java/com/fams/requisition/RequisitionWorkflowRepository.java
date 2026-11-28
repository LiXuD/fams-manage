package com.fams.requisition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Fixed rows used by requisition submission, approval and allocation transactions. */
@Repository
@Profile("fams-product")
class RequisitionWorkflowRepository {
    record Header(long id, long version, long requestVersion, long creatorAccountId, String requestStatus,
            String parameterSnapshotJson, String requestType, LocalDate expectedReturnDate, Long sourceRequestId,
            Long sourceDemandId) {}
    record Proposal(long id, long previousRequestVersion, String proposalJson) {}
    record Assignment(long id, long processorAccountId) {}
    record Predecessor(long assetId, long businessLockId, String allocationStatus) {}
    record Asset(long id, long version, long categoryId, Long brandId, String assetCode, String name, String model,
            String cardStage, String lifecycleStatus, String exceptionStatus) {}
    record AssetLock(LocalDateTime releasedAt, String businessType, long businessId, long businessItemId) {}
    record Replay(long id, long resourceId, String payloadSha256, String responseBodyJson) {}

    record Parameters(long id, String snapshotJson) {}
    record DemandRow(long id, long requestId, long lineNo,
            long categoryId, long categoryVersionSnapshot, String categoryNameSnapshot,
            String specification, String preferredBrand, String preferredModel,
            String purpose, LocalDate expectedDate, String custodyType,
            long targetOrganizationId, long organizationVersionSnapshot, Long targetEmployeeId,
            Long targetDepartmentEmployeeId, long employeeVersionSnapshot, long targetLocationId,
            long locationVersionSnapshot, String targetSnapshotJson, long requestedQuantity,
            long pendingAllocationQuantity, long pendingHandoverQuantity, long completedQuantity,
            long unfulfillableQuantity, long cancelledQuantity, long version) {
        long employeeId() {
            return targetEmployeeId == null ? targetDepartmentEmployeeId : targetEmployeeId;
        }
    }

    private static final String DEMAND_COLUMNS = """
                SELECT
                id,request_id,line_no,category_id,
                category_version_snapshot,category_name_snapshot,specification,preferred_brand,
                preferred_model,purpose,expected_date,custody_type,
                target_organization_id,organization_version_snapshot,target_employee_id,target_department_employee_id,
                employee_version_snapshot,target_location_id,location_version_snapshot,target_snapshot_json,
                requested_quantity,pending_allocation_quantity,pending_handover_quantity,completed_quantity,
                unfulfillable_quantity,cancelled_quantity,version
                FROM fams_requisition_demand
                """;
    private static final DataClassRowMapper<DemandRow> DEMAND = new DataClassRowMapper<>(DemandRow.class);
    private static final DataClassRowMapper<Parameters> PARAMETERS = new DataClassRowMapper<>(Parameters.class);
    private static final DataClassRowMapper<Header> HEADER = new DataClassRowMapper<>(Header.class);
    private static final DataClassRowMapper<Proposal> PROPOSAL = new DataClassRowMapper<>(Proposal.class);
    private static final DataClassRowMapper<Assignment> ASSIGNMENT = new DataClassRowMapper<>(Assignment.class);
    private static final DataClassRowMapper<Predecessor> PREDECESSOR = new DataClassRowMapper<>(Predecessor.class);
    private static final DataClassRowMapper<Asset> ASSET = new DataClassRowMapper<>(Asset.class);
    private static final DataClassRowMapper<AssetLock> ASSETLOCK = new DataClassRowMapper<>(AssetLock.class);
    private static final DataClassRowMapper<Replay> REPLAY = new DataClassRowMapper<>(Replay.class);

    private final JdbcTemplate db;

    RequisitionWorkflowRepository(JdbcTemplate db) {
        this.db = db;
    }

    Header lockHeader(long id) {
        return db.query("""
                SELECT id,version,request_version,creator_account_id,request_status,parameter_snapshot_json,
                       request_type,expected_return_date,source_request_id,source_demand_id
                FROM fams_requisition WHERE id=? FOR UPDATE
                """, HEADER, id).stream().findFirst().orElse(null);
    }

    Proposal lockPendingProposal(long id, long requestVersion) {
        return db.query("""
                SELECT id,previous_request_version,proposal_json FROM fams_requisition_change_proposal
                WHERE request_id=? AND request_version=? AND proposal_status='PENDING' FOR UPDATE
                """, PROPOSAL, id, requestVersion).stream().findFirst().orElse(null);
    }

    Assignment lockOwner(long id) {
        return db.query("""
                SELECT id,processor_account_id FROM fams_requisition_ownership
                WHERE request_id=? AND archived_at IS NULL FOR UPDATE
                """, ASSIGNMENT, id).stream().findFirst().orElse(null);
    }

    Predecessor lockPredecessor(long allocationId, long requestId, long demandId) {
        return db.query("""
                SELECT asset_id,business_lock_id,allocation_status FROM fams_requisition_allocation
                WHERE id=? AND request_id=? AND demand_id=? FOR UPDATE
                """, PREDECESSOR, allocationId, requestId, demandId).stream().findFirst().orElse(null);
    }

    Asset lockAsset(long assetId) {
        return db.query("""
                SELECT id,version,category_id,brand_id,asset_code,name,model,card_stage,lifecycle_status,exception_status
                FROM fams_asset WHERE id=? FOR UPDATE
                """, ASSET, assetId).stream().findFirst().orElse(null);
    }

    AssetLock lockAssetLink(long lockId) {
        return db.query("""
                SELECT released_at,business_type,business_id,business_item_id
                FROM fams_asset_business_lock WHERE id=? FOR UPDATE
                """, ASSETLOCK, lockId).stream().findFirst().orElse(null);
    }

    Replay lockReplay(long actorId, String operation, String key) {
        return db.query("""
                SELECT id,resource_id,payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=? FOR UPDATE
                """, REPLAY, actorId, operation, key).stream().findFirst().orElse(null);
    }

    boolean hasActiveAssetLink(long assetId) {
        return !db.queryForList("""
                SELECT id FROM fams_asset_business_lock WHERE asset_id=? AND released_at IS NULL FOR UPDATE
                """, Long.class, assetId).isEmpty();
    }

    boolean hasApprovedDecision(long request, long version) {
        return !db.queryForList("""
                SELECT id FROM fams_requisition_decision
                WHERE request_id=? AND request_version=? AND decision_result='APPROVED'
                """, Long.class, request, version).isEmpty();
    }

    boolean hasActiveOwnership(long requestId) {
        return !db.queryForList("""
                SELECT id FROM fams_requisition_ownership WHERE request_id=? AND archived_at IS NULL
                """, Long.class, requestId).isEmpty();
    }

    boolean hasPendingChange(long requestId) {
        return !db.queryForList("""
                SELECT id FROM fams_requisition_change_proposal WHERE request_id=? AND proposal_status='PENDING'
                """, Long.class, requestId).isEmpty();
    }

    Long lockLatestFollowup(long demandId) {
        return db.queryForList("""
                SELECT latest_request_id FROM fams_requisition_followup WHERE source_demand_id=? FOR UPDATE
                """, Long.class, demandId).stream().findFirst().orElse(null);
    }
    DemandRow lockDemand(long request, long demand) {
        return db.query(DEMAND_COLUMNS + " WHERE request_id=? AND id=? FOR UPDATE", DEMAND, request, demand)
                .stream().findFirst().orElse(null);
    }

    List<DemandRow> demands(long request) {
        return db.query(DEMAND_COLUMNS + " WHERE request_id=? ORDER BY line_no", DEMAND, request);
    }

    Parameters parameters() {
        return db.query("""
                SELECT v.id,v.snapshot_json FROM fams_business_parameter_state s
                JOIN fams_business_parameter_version v ON v.id=s.current_version_id WHERE s.singleton_id=1
                """, PARAMETERS).stream().findFirst().orElse(null);
    }

}
