package com.fams.requisition;

import java.util.List;
import java.util.Objects;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Current requisition, ownership and asset facts for controlled reassignment. */
@Repository
@Profile("fams-product")
class RequisitionReassignmentRepository {
    record Header(long version, String requestStatus) {}
    record Owner(long id, long processorAccountId, long ownershipVersion) {}
    record TargetAccount(Long employeeId, String status, Boolean initialPasswordRequired) {}
    record StoredReply(String payloadSha256, String responseBodyJson) {}
    record Allocation(long id, long version, String allocationStatus, long assetId, long demandId, Long businessLockId) {}
    record Asset(long version, String assetCode) {}

    private static final DataClassRowMapper<Header> HEADER = new DataClassRowMapper<>(Header.class);
    private static final DataClassRowMapper<Owner> OWNER = new DataClassRowMapper<>(Owner.class);
    private static final DataClassRowMapper<TargetAccount> TARGET = new DataClassRowMapper<>(TargetAccount.class);
    private static final DataClassRowMapper<StoredReply> REPLY = new DataClassRowMapper<>(StoredReply.class);
    private static final DataClassRowMapper<Allocation> ITEM = new DataClassRowMapper<>(Allocation.class);
    private static final DataClassRowMapper<Asset> ASSET = new DataClassRowMapper<>(Asset.class);

    private final JdbcTemplate db;

    RequisitionReassignmentRepository(JdbcTemplate db) {
        this.db = db;
    }

    Header lockHeader(long requestId) {
        return db.query("""
                SELECT version,request_status FROM fams_requisition WHERE id=? FOR UPDATE
                """, HEADER, requestId).stream().findFirst().orElse(null);
    }

    List<Owner> lockOwners(long requestId) {
        return db.query("""
                SELECT id,processor_account_id,ownership_version
                FROM fams_requisition_ownership WHERE request_id=? AND archived_at IS NULL FOR UPDATE
                """, OWNER, requestId);
    }

    List<RequisitionViews.Operator> operators(long currentProcessor) {
        return db.query("""
                SELECT a.id,e.name FROM fams_system_account a
                JOIN fams_employee e ON e.id=a.employee_id JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=a.id
                WHERE a.status='ENABLED' AND a.initial_password_required=FALSE AND e.status='ACTIVE'
                  AND o.status='ACTIVE' AND r.role_code='WAREHOUSE_OPERATOR' AND a.id<>? ORDER BY a.id
                """, (rs, row) -> new RequisitionViews.Operator(rs.getString("id"), rs.getString("name")),
                currentProcessor);
    }

    StoredReply lockDeclarationReply(long actorId, String key) {
        return db.query("""
                SELECT payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id='declareRequisitionProcessorUnavailable'
                  AND idempotency_key=? FOR UPDATE
                """, REPLY, actorId, key).stream().findFirst().orElse(null);
    }

    StoredReply lockReassignmentReply(long actorId, String key) {
        return db.query("""
                SELECT payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id='reassignRequisition'
                  AND idempotency_key=? AND expires_at>CURRENT_TIMESTAMP(3) FOR UPDATE
                """, REPLY, actorId, key).stream().findFirst().orElse(null);
    }

    TargetAccount lockTargetAccount(long accountId) {
        return db.query("""
                SELECT employee_id,status,initial_password_required FROM fams_system_account WHERE id=? FOR UPDATE
                """, TARGET, accountId).stream().findFirst().orElse(null);
    }

    boolean lockEligibleOperator(long accountId, Long employeeId) {
        return !db.queryForList("""
                SELECT e.id FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=? WHERE e.id=? AND e.status='ACTIVE'
                  AND o.status='ACTIVE' AND r.role_code='WAREHOUSE_OPERATOR' FOR UPDATE
                """, Long.class, accountId, employeeId).isEmpty();
    }

    void lockDemands(long requestId) {
        db.queryForList("""
                SELECT id FROM fams_requisition_demand WHERE request_id=? ORDER BY id FOR UPDATE
                """, Long.class, requestId);
    }

    List<Allocation> lockAllocations(long requestId) {
        return db.query("""
                SELECT id,version,allocation_status,asset_id,demand_id,business_lock_id
                FROM fams_requisition_allocation WHERE request_id=? ORDER BY asset_id,id FOR UPDATE
                """, ITEM, requestId);
    }

    Asset lockAsset(long assetId) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT version,asset_code FROM fams_asset WHERE id=? FOR UPDATE
                """, ASSET, assetId));
    }

    List<Long> lockActiveAssetLinks(long requestId, Allocation item) {
        return db.queryForList("""
                SELECT lock_version FROM fams_asset_business_lock WHERE business_type='REQUISITION'
                  AND business_id=? AND business_item_id=? AND asset_id=? AND id=?
                  AND released_at IS NULL FOR UPDATE
                """, Long.class, requestId, item.demandId(), item.assetId(), item.businessLockId());
    }
}
