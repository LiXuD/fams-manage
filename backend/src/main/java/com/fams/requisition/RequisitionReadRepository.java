package com.fams.requisition;

import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** List, availability and historical detail projections for requisitions. */
@Repository
@Profile("fams-product")
class RequisitionReadRepository {
    record SummaryRow(Long id, String requestNo, Long creatorAccountId,
            String creatorUsernameSnapshot, String requestStatus, long requestVersion,
            Long parameterVersionId, String parameterSnapshotJson, Long sourceRequestId,
            Long sourceDemandId, String sourceReasonSnapshotJson, LocalDateTime submittedAt,
            LocalDateTime completedAt, long version, LocalDateTime createdAt,
            LocalDateTime updatedAt, String requestType, LocalDate expectedReturnDate) {}
    record HandoverRow(Long allocationId, Long deliveredByAccountId, LocalDateTime deliveredAt,
            LocalDateTime receiptDeadlineAt, String destinationText, Long temporaryEmployeeId,
            String deliveryEvidence, String targetSnapshotJson, String formalCustodySnapshotJson) {}
    record EventRow(Long id, Long allocationId, String eventType,
            Long actorAccountId, LocalDateTime occurredAt, String observedAssetCode,
            String evidenceText, long allocationVersionBefore, long allocationVersionAfter,
            Long auditEventId) {}
    record DecisionRow(Long id, Long requestId, long requestVersion,
            String decisionResult, String approvedScopeJson, String commentText,
            Long decidedByAccountId, LocalDateTime decidedAt, Long auditEventId) {}
    record AllocationRow(Long id, Long requestId, Long demandId,
            Long ownershipId, Long assetId, long assetVersionSnapshot,
            String assetSnapshotJson, Long businessLockId, String allocationStatus,
            Long predecessorAllocationId, long version, LocalDateTime allocatedAt,
            LocalDateTime deliveredAt, LocalDateTime receivedAt, LocalDateTime cancelledAt,
            String cancellationReason, Long auditEventId, String approvedTargetJson,
            Long receiptTargetEmployeeId, long lockVersion) {}
    record UnfulfillableRow(Long id, Long requestId, Long demandId,
            long quantity, String reasonCode, String reasonDescription,
            String requirementSnapshotJson, String inventoryQuerySummaryJson, Long recordedByAccountId,
            LocalDateTime recordedAt, Long auditEventId) {}
    record OwnershipRow(Long id, Long requestId, Long processorAccountId,
            long ownershipVersion, LocalDateTime acquiredAt, LocalDateTime archivedAt,
            String archiveReason, Integer activeGuard) {}
    record ChangeRow(Long id, Long requestId, long requestVersion,
            long previousRequestVersion, String previousRequestStatus, String proposalJson,
            String proposalStatus, Long proposedByAccountId, LocalDateTime proposedAt,
            LocalDateTime decidedAt, Long auditEventId) {}
    record FollowupRow(Long sourceRequestId, Long sourceDemandId, Long latestRequestId,
            long version, LocalDateTime updatedAt) {}
    record InventoryRow(Long id, String assetCode, String name,
            Long brandId, String model, long version,
            Long categoryId) {}

    record FollowupReasonRow(String reasonCode, String reasonDescription, int quantity, LocalDateTime recordedAt) {}

    private static final DataClassRowMapper<FollowupReasonRow> FOLLOWUP_REASON =
            new DataClassRowMapper<>(FollowupReasonRow.class);
    private static final DataClassRowMapper<SummaryRow> SUMMARY = new DataClassRowMapper<>(SummaryRow.class);
    private static final DataClassRowMapper<HandoverRow> HANDOVER = new DataClassRowMapper<>(HandoverRow.class);
    private static final DataClassRowMapper<EventRow> HANDOVER_EVENT = new DataClassRowMapper<>(EventRow.class);
    private static final DataClassRowMapper<DecisionRow> DECISION = new DataClassRowMapper<>(DecisionRow.class);
    private static final DataClassRowMapper<AllocationRow> ALLOCATION = new DataClassRowMapper<>(AllocationRow.class);
    private static final DataClassRowMapper<UnfulfillableRow> UNFULFILLABLE =
            new DataClassRowMapper<>(UnfulfillableRow.class);
    private static final DataClassRowMapper<OwnershipRow> OWNERSHIP = new DataClassRowMapper<>(OwnershipRow.class);
    private static final DataClassRowMapper<ChangeRow> CHANGE_PROPOSAL = new DataClassRowMapper<>(ChangeRow.class);
    private static final DataClassRowMapper<FollowupRow> FOLLOWUP = new DataClassRowMapper<>(FollowupRow.class);
    private static final DataClassRowMapper<InventoryRow> INVENTORY_ASSET = new DataClassRowMapper<>(InventoryRow.class);

    private static final String SUMMARY_COLUMNS = """
                SELECT
                r.id,r.request_no,r.creator_account_id,r.creator_username_snapshot,
                r.request_status,r.request_version,r.parameter_version_id,r.parameter_snapshot_json,
                r.source_request_id,r.source_demand_id,r.source_reason_snapshot_json,r.submitted_at,
                r.completed_at,r.version,r.created_at,r.updated_at,
                r.request_type,r.expected_return_date
                """;
    private static final String INVENTORY_ASSET_COLUMNS = """
                SELECT
                a.id,a.asset_code,a.name,a.brand_id,
                a.model,a.version,a.category_id
                """;

    private static final String AVAILABLE = " FROM fams_asset a WHERE a.category_id=? AND a.card_stage='ACTIVE'"
            + " AND a.lifecycle_status='IN_STOCK' AND a.exception_status='NORMAL'"
            + " AND NOT EXISTS (SELECT 1 FROM fams_asset_business_lock l WHERE l.asset_id=a.id AND l.released_at IS NULL)";

    private final JdbcTemplate db;

    RequisitionReadRepository(JdbcTemplate db) {
        this.db = db;
    }

    SummaryRow summary(long id) {
        return db.query(SUMMARY_COLUMNS + " FROM fams_requisition r WHERE r.id=?", SUMMARY, id)
                .stream().findFirst().orElse(null);
    }

    List<SummaryRow> summaries(Current current, String status, int size, int offset) {
        var args = new ArrayList<Object>();
        String from = summaryFilter(current, status, args);
        args.add(size);
        args.add(offset);
        return db.query(SUMMARY_COLUMNS + from + " ORDER BY updated_at DESC,r.id DESC LIMIT ? OFFSET ?",
                SUMMARY, args.toArray());
    }

    long countSummaries(Current current, String status) {
        var args = new ArrayList<Object>();
        String from = summaryFilter(current, status, args);
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + from, Long.class, args.toArray()));
    }

    boolean isVisible(Current current, long id) {
        var args = new ArrayList<Object>();
        String from = visibleFrom(current, args);
        args.add(id);
        return !db.queryForList("SELECT r.id" + from + " AND r.id=?", Long.class, args.toArray()).isEmpty();
    }

    private String summaryFilter(Current current, String status, List<Object> args) {
        String from = visibleFrom(current, args);
        args.add(status);
        args.add(status);
        return from + " AND (? IS NULL OR request_status=?)";
    }

    private String visibleFrom(Current current, List<Object> args) {
        return " FROM fams_requisition r WHERE (" + scope(current, args) + ")";
    }

    private String scope(Current current, List<Object> args) {
        args.add(current.id());
        String result = "r.creator_account_id=?";
        if (current.has(Role.ASSET_ADMIN)) {
            return result + " OR r.submitted_at IS NOT NULL";
        }
        if (current.has(Role.WAREHOUSE_OPERATOR)) {
            args.add(current.id());
            return result
                    + " OR r.request_status IN"
                    + " ('WAITING_WAREHOUSE_CLAIM','WAREHOUSE_PROCESSING','WAITING_HANDOVER',"
                    + "'PARTIALLY_COMPLETED','COMPLETED','UNFULFILLABLE')"
                    + " OR (r.request_status='PENDING_ADMIN_DECISION' AND EXISTS (SELECT 1 FROM"
                    + " fams_requisition_change_proposal p WHERE p.request_id=r.id AND"
                    + " p.proposal_status='PENDING')) OR (r.request_status='CANCELLED' AND EXISTS"
                    + " (SELECT 1 FROM fams_requisition_ownership o WHERE o.request_id=r.id AND"
                    + " o.processor_account_id=?))";
        }
        args.add(current.employeeId());
        args.add(current.employeeId());
        result +=
                " OR EXISTS (SELECT 1 FROM fams_requisition_demand d WHERE d.request_id=r.id "
                        + "AND (d.target_employee_id=? OR d.target_department_employee_id=?))";
        if (current.has(Role.DEPARTMENT_ASSET_MANAGER)) {
            args.add(current.organizationId());
            result +=
                    " OR EXISTS (SELECT 1 FROM fams_requisition_demand d WHERE d.request_id=r.id"
                            + " AND d.target_organization_id=?)";
        }
        return result;
    }

    List<InventoryRow> inventory(long category, int size, int offset) {
        return db.query(INVENTORY_ASSET_COLUMNS + AVAILABLE + " ORDER BY a.id LIMIT ? OFFSET ?",
                INVENTORY_ASSET, category, size, offset);
    }

    long available(long category) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + AVAILABLE, Long.class, category));
    }

    List<HandoverRow> handovers(long id) {
        return db.query("""
                SELECT
                h.allocation_id,h.delivered_by_account_id,h.delivered_at,h.receipt_deadline_at,
                h.destination_text,h.temporary_employee_id,h.delivery_evidence,h.target_snapshot_json,
                h.formal_custody_snapshot_json
                FROM fams_requisition_handover h JOIN fams_requisition_allocation a ON a.id=h.allocation_id
                WHERE a.request_id=? ORDER BY a.id
                """, HANDOVER, id);
    }

    List<EventRow> events(long id) {
        return db.query("""
                SELECT
                e.id,e.allocation_id,e.event_type,e.actor_account_id,
                e.occurred_at,e.observed_asset_code,e.evidence_text,e.allocation_version_before,
                e.allocation_version_after,e.audit_event_id
                FROM fams_requisition_handover_event e JOIN fams_requisition_allocation a ON a.id=e.allocation_id
                WHERE a.request_id=? ORDER BY e.id
                """, HANDOVER_EVENT, id);
    }

    List<DecisionRow> decisions(long id) {
        return db.query("""
                SELECT
                id,request_id,request_version,decision_result,
                approved_scope_json,comment_text,decided_by_account_id,decided_at,
                audit_event_id
                FROM fams_requisition_decision WHERE request_id=? ORDER BY id
                """, DECISION, id);
    }

    List<AllocationRow> allocations(long id) {
        return db.query("""
                SELECT
                a.id,a.request_id,a.demand_id,a.ownership_id,
                a.asset_id,a.asset_version_snapshot,a.asset_snapshot_json,a.business_lock_id,
                a.allocation_status,a.predecessor_allocation_id,a.version,a.allocated_at,
                a.delivered_at,a.received_at,a.cancelled_at,a.cancellation_reason,
                a.audit_event_id,a.approved_target_json,a.receipt_target_employee_id,l.lock_version
                FROM fams_requisition_allocation a JOIN fams_asset_business_lock l ON l.id=a.business_lock_id
                WHERE a.request_id=? ORDER BY a.id
                """, ALLOCATION, id);
    }

    List<UnfulfillableRow> unfulfillable(long id) {
        return db.query("""
                SELECT
                id,request_id,demand_id,quantity,
                reason_code,reason_description,requirement_snapshot_json,inventory_query_summary_json,
                recorded_by_account_id,recorded_at,audit_event_id
                FROM fams_requisition_unfulfillable WHERE request_id=? ORDER BY id
                """, UNFULFILLABLE, id);
    }

    List<OwnershipRow> ownership(long id) {
        return db.query("""
                SELECT
                id,request_id,processor_account_id,ownership_version,
                acquired_at,archived_at,archive_reason,active_guard
                FROM fams_requisition_ownership WHERE request_id=? ORDER BY id
                """, OWNERSHIP, id);
    }

    List<ChangeRow> changes(long id) {
        return db.query("""
                SELECT
                id,request_id,request_version,previous_request_version,
                previous_request_status,proposal_json,proposal_status,proposed_by_account_id,
                proposed_at,decided_at,audit_event_id
                FROM fams_requisition_change_proposal WHERE request_id=? ORDER BY id
                """, CHANGE_PROPOSAL, id);
    }

    List<FollowupReasonRow> followupReasons(long requestId, long demandId) {
        return db.query("""
                SELECT reason_code,reason_description,quantity,recorded_at
                FROM fams_requisition_unfulfillable WHERE request_id=? AND demand_id=? ORDER BY id
                """, FOLLOWUP_REASON, requestId, demandId);
    }

    List<FollowupRow> followups(long id) {
        return db.query("""
                SELECT
                source_request_id,source_demand_id,latest_request_id,version,
                updated_at
                FROM fams_requisition_followup WHERE source_request_id=?
                """, FOLLOWUP, id);
    }
}
