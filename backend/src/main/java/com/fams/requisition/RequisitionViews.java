package com.fams.requisition;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fams.masterdata.RequisitionMasterDataPort;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Typed wire shapes of the requisition domain core and handover exits, mirroring the frozen
 * pre-JAVA-14b1 row projections. {@code RequisitionService.clean} semantics: identifier columns
 * stringify, DATETIME columns become ISO instants (Timestamp/LocalDateTime driver shapes),
 * DATE columns become yyyy-MM-dd strings, JSON columns stay raw JSON trees and every other
 * column keeps its JDBC value; each column key is always present, explicit nulls included
 * (global JsonConfiguration inclusion is ALWAYS). The handover pending/receipt projections
 * keep the pre-refactor handover clean(): only LocalDateTime converts, so DATETIME values of
 * other driver shapes pass through verbatim (Object components, OpenLoanRef precedent).
 */
public final class RequisitionViews {
    private RequisitionViews() {
    }

    /** Responses persisted in idempotency records expose their resource version. */
    public sealed interface Reply permits Detail, ReceiptResult {
        long version();
    }

    public record Page<T>(List<T> items, long total, int page, int pageSize) {
        public Page {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /**
     * Catalog envelope; item choices are the already typed masterdata rows where organizationId
     * exists only on the employee kind (NON_NULL conditional key frozen by JAVA-09).
     */
    public record CatalogPage(
            List<RequisitionMasterDataPort.CatalogChoice> items,
            int page,
            int pageSize,
            String employeeId,
            String organizationId,
            boolean canApplyShared) {
        public CatalogPage {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /** fams_requisition header row, the list item and detail prefix shape. */
    public record Summary(
            String id,
            String requestNo,
            String creatorAccountId,
            String creatorUsernameSnapshot,
            String requestStatus,
            long requestVersion,
            String parameterVersionId,
            JsonNode parameterSnapshotJson,
            String sourceRequestId,
            String sourceDemandId,
            JsonNode sourceReasonSnapshotJson,
            String submittedAt,
            String completedAt,
            long version,
            String createdAt,
            String updatedAt,
            String requestType,
            String expectedReturnDate) {
    }

    public record Demand(
            String id,
            String requestId,
            long lineNo,
            String categoryId,
            long categoryVersionSnapshot,
            String categoryNameSnapshot,
            String specification,
            String preferredBrand,
            String preferredModel,
            String purpose,
            String expectedDate,
            String custodyType,
            String targetOrganizationId,
            long organizationVersionSnapshot,
            String targetEmployeeId,
            String targetDepartmentEmployeeId,
            long employeeVersionSnapshot,
            String targetLocationId,
            long locationVersionSnapshot,
            JsonNode targetSnapshotJson,
            long requestedQuantity,
            long pendingAllocationQuantity,
            long pendingHandoverQuantity,
            long completedQuantity,
            long unfulfillableQuantity,
            long cancelledQuantity,
            long version) {
    }

    public record Handover(
            String allocationId,
            String deliveredByAccountId,
            String deliveredAt,
            String receiptDeadlineAt,
            String destinationText,
            String temporaryEmployeeId,
            String deliveryEvidence,
            JsonNode targetSnapshotJson,
            JsonNode formalCustodySnapshotJson) {
    }

    public record HandoverEvent(
            String id,
            String allocationId,
            String eventType,
            String actorAccountId,
            String occurredAt,
            String observedAssetCode,
            String evidenceText,
            long allocationVersionBefore,
            long allocationVersionAfter,
            String auditEventId) {
    }

    public record Decision(
            String id,
            String requestId,
            long requestVersion,
            String decisionResult,
            JsonNode approvedScopeJson,
            String commentText,
            String decidedByAccountId,
            String decidedAt,
            String auditEventId) {
    }

    public record Allocation(
            String id,
            String requestId,
            String demandId,
            String ownershipId,
            String assetId,
            long assetVersionSnapshot,
            JsonNode assetSnapshotJson,
            String businessLockId,
            String allocationStatus,
            String predecessorAllocationId,
            long version,
            String allocatedAt,
            String deliveredAt,
            String receivedAt,
            String cancelledAt,
            String cancellationReason,
            String auditEventId,
            JsonNode approvedTargetJson,
            String receiptTargetEmployeeId,
            long lockVersion) {
    }

    public record Unfulfillable(
            String id,
            String requestId,
            String demandId,
            long quantity,
            String reasonCode,
            String reasonDescription,
            JsonNode requirementSnapshotJson,
            JsonNode inventoryQuerySummaryJson,
            String recordedByAccountId,
            String recordedAt,
            String auditEventId) {
    }

    /** activeGuard keeps its raw JDBC value: the TINYINT driver shape is not fixed. */
    public record Ownership(
            String id,
            String requestId,
            String processorAccountId,
            long ownershipVersion,
            String acquiredAt,
            String archivedAt,
            String archiveReason,
            Object activeGuard) {
    }

    public record ChangeProposal(
            String id,
            String requestId,
            long requestVersion,
            long previousRequestVersion,
            String previousRequestStatus,
            JsonNode proposalJson,
            String proposalStatus,
            String proposedByAccountId,
            String proposedAt,
            String decidedAt,
            String auditEventId) {
    }

    public record Followup(
            String sourceRequestId,
            String sourceDemandId,
            String latestRequestId,
            long version,
            String updatedAt) {
    }

    /** get/create/revise/submit/change/cancel/decide/claim/allocate/unfulfillable/dispute/followup body. */
    public record Detail(
            String id,
            String requestNo,
            String creatorAccountId,
            String creatorUsernameSnapshot,
            String requestStatus,
            long requestVersion,
            String parameterVersionId,
            JsonNode parameterSnapshotJson,
            String sourceRequestId,
            String sourceDemandId,
            JsonNode sourceReasonSnapshotJson,
            String submittedAt,
            String completedAt,
            long version,
            String createdAt,
            String updatedAt,
            String requestType,
            String expectedReturnDate,
            List<Demand> demands,
            List<Handover> handovers,
            List<HandoverEvent> handoverEvents,
            List<Decision> decisions,
            List<Allocation> allocations,
            List<Unfulfillable> unfulfillable,
            List<Ownership> ownership,
            List<ChangeProposal> changes,
            List<Followup> followups) implements Reply {
        public Detail {
            demands = demands == null ? null : List.copyOf(demands);
            handovers = handovers == null ? null : List.copyOf(handovers);
            handoverEvents = handoverEvents == null ? null : List.copyOf(handoverEvents);
            decisions = decisions == null ? null : List.copyOf(decisions);
            allocations = allocations == null ? null : List.copyOf(allocations);
            unfulfillable = unfulfillable == null ? null : List.copyOf(unfulfillable);
            ownership = ownership == null ? null : List.copyOf(ownership);
            changes = changes == null ? null : List.copyOf(changes);
            followups = followups == null ? null : List.copyOf(followups);
        }
    }

    /** Inventory picker row (fams_asset columns narrowed by the inventory query). */
    public record InventoryAsset(
            String id,
            String assetCode,
            String name,
            String brandId,
            String model,
            long version,
            String categoryId) {
    }

    /** Pending receipt row under the handover clean projection. */
    public record PendingReceiptItem(
            String id,
            String requestId,
            String requestNo,
            JsonNode assetSnapshotJson,
            long version,
            Object deliveredAt,
            Object receiptDeadlineAt,
            String destinationText) {
    }

    public record Grant(
            String grant, String expiresAt, long requestVersion, long allocationVersion) {
    }

    public record ReceiptResult(String allocationId, String requestId, String result, long version)
            implements Reply {
    }

    /** Receipt head delivered_at/receipt_deadline_at stay raw JDBC values (handover clean). */
    public record ReceiptHandover(Object deliveredAt, Object receiptDeadlineAt, String destinationText) {
    }

    public record ReceiptDetail(
            String requestId,
            String requestNo,
            String requestType,
            String expectedReturnDate,
            long requestVersion,
            String allocationId,
            String allocationStatus,
            long allocationVersion,
            JsonNode asset,
            ReceiptHandover handover) {
    }

    static Summary summary(ObjectMapper json, RequisitionReadRepository.SummaryRow row) {
        return new Summary(
                nullableText(row.id()),
                row.requestNo(),
                nullableText(row.creatorAccountId()),
                row.creatorUsernameSnapshot(),
                row.requestStatus(),
                row.requestVersion(),
                nullableText(row.parameterVersionId()),
                node(json, row.parameterSnapshotJson()),
                nullableText(row.sourceRequestId()),
                nullableText(row.sourceDemandId()),
                node(json, row.sourceReasonSnapshotJson()),
                time(row.submittedAt()),
                time(row.completedAt()),
                row.version(),
                time(row.createdAt()),
                time(row.updatedAt()),
                row.requestType(),
                nullableText(row.expectedReturnDate()));
    }

    static Detail detail(
            ObjectMapper json,
            RequisitionReadRepository.SummaryRow header,
            List<RequisitionWorkflowRepository.DemandRow> demandRows,
            List<RequisitionReadRepository.HandoverRow> handoverRows,
            List<RequisitionReadRepository.EventRow> handoverEventRows,
            List<RequisitionReadRepository.DecisionRow> decisionRows,
            List<RequisitionReadRepository.AllocationRow> allocationRows,
            List<RequisitionReadRepository.UnfulfillableRow> unfulfillableRows,
            List<RequisitionReadRepository.OwnershipRow> ownershipRows,
            List<RequisitionReadRepository.ChangeRow> changeRows,
            List<RequisitionReadRepository.FollowupRow> followupRows) {
        var s = summary(json, header);
        return new Detail(
                s.id(),
                s.requestNo(),
                s.creatorAccountId(),
                s.creatorUsernameSnapshot(),
                s.requestStatus(),
                s.requestVersion(),
                s.parameterVersionId(),
                s.parameterSnapshotJson(),
                s.sourceRequestId(),
                s.sourceDemandId(),
                s.sourceReasonSnapshotJson(),
                s.submittedAt(),
                s.completedAt(),
                s.version(),
                s.createdAt(),
                s.updatedAt(),
                s.requestType(),
                s.expectedReturnDate(),
                demandRows.stream().map(row -> demand(json, row)).toList(),
                handoverRows.stream().map(row -> handover(json, row)).toList(),
                handoverEventRows.stream().map(row -> handoverEvent(row)).toList(),
                decisionRows.stream().map(row -> decision(json, row)).toList(),
                allocationRows.stream().map(row -> allocation(json, row)).toList(),
                unfulfillableRows.stream().map(row -> unfulfillable(json, row)).toList(),
                ownershipRows.stream().map(RequisitionViews::ownership).toList(),
                changeRows.stream().map(row -> changeProposal(json, row)).toList(),
                followupRows.stream().map(RequisitionViews::followup).toList());
    }

    static Demand demand(ObjectMapper json, RequisitionWorkflowRepository.DemandRow row) {
        return new Demand(
                Long.toString(row.id()),
                Long.toString(row.requestId()),
                row.lineNo(),
                Long.toString(row.categoryId()),
                row.categoryVersionSnapshot(),
                row.categoryNameSnapshot(),
                row.specification(),
                row.preferredBrand(),
                row.preferredModel(),
                row.purpose(),
                row.expectedDate().toString(),
                row.custodyType(),
                Long.toString(row.targetOrganizationId()),
                row.organizationVersionSnapshot(),
                java.util.Objects.toString(row.targetEmployeeId(), null),
                java.util.Objects.toString(row.targetDepartmentEmployeeId(), null),
                row.employeeVersionSnapshot(),
                Long.toString(row.targetLocationId()),
                row.locationVersionSnapshot(),
                json.readTree(row.targetSnapshotJson()),
                row.requestedQuantity(),
                row.pendingAllocationQuantity(),
                row.pendingHandoverQuantity(),
                row.completedQuantity(),
                row.unfulfillableQuantity(),
                row.cancelledQuantity(),
                row.version());
    }

    static Handover handover(ObjectMapper json, RequisitionReadRepository.HandoverRow row) {
        return new Handover(
                nullableText(row.allocationId()),
                nullableText(row.deliveredByAccountId()),
                time(row.deliveredAt()),
                time(row.receiptDeadlineAt()),
                row.destinationText(),
                nullableText(row.temporaryEmployeeId()),
                row.deliveryEvidence(),
                node(json, row.targetSnapshotJson()),
                node(json, row.formalCustodySnapshotJson()));
    }

    static HandoverEvent handoverEvent(RequisitionReadRepository.EventRow row) {
        return new HandoverEvent(
                nullableText(row.id()),
                nullableText(row.allocationId()),
                row.eventType(),
                nullableText(row.actorAccountId()),
                time(row.occurredAt()),
                row.observedAssetCode(),
                row.evidenceText(),
                row.allocationVersionBefore(),
                row.allocationVersionAfter(),
                nullableText(row.auditEventId()));
    }

    static Decision decision(ObjectMapper json, RequisitionReadRepository.DecisionRow row) {
        return new Decision(
                nullableText(row.id()),
                nullableText(row.requestId()),
                row.requestVersion(),
                row.decisionResult(),
                node(json, row.approvedScopeJson()),
                row.commentText(),
                nullableText(row.decidedByAccountId()),
                time(row.decidedAt()),
                nullableText(row.auditEventId()));
    }

    static Allocation allocation(ObjectMapper json, RequisitionReadRepository.AllocationRow row) {
        return new Allocation(
                nullableText(row.id()),
                nullableText(row.requestId()),
                nullableText(row.demandId()),
                nullableText(row.ownershipId()),
                nullableText(row.assetId()),
                row.assetVersionSnapshot(),
                node(json, row.assetSnapshotJson()),
                nullableText(row.businessLockId()),
                row.allocationStatus(),
                nullableText(row.predecessorAllocationId()),
                row.version(),
                time(row.allocatedAt()),
                time(row.deliveredAt()),
                time(row.receivedAt()),
                time(row.cancelledAt()),
                row.cancellationReason(),
                nullableText(row.auditEventId()),
                node(json, row.approvedTargetJson()),
                nullableText(row.receiptTargetEmployeeId()),
                row.lockVersion());
    }

    static Unfulfillable unfulfillable(ObjectMapper json, RequisitionReadRepository.UnfulfillableRow row) {
        return new Unfulfillable(
                nullableText(row.id()),
                nullableText(row.requestId()),
                nullableText(row.demandId()),
                row.quantity(),
                row.reasonCode(),
                row.reasonDescription(),
                node(json, row.requirementSnapshotJson()),
                node(json, row.inventoryQuerySummaryJson()),
                nullableText(row.recordedByAccountId()),
                time(row.recordedAt()),
                nullableText(row.auditEventId()));
    }

    static Ownership ownership(RequisitionReadRepository.OwnershipRow row) {
        return new Ownership(
                nullableText(row.id()),
                nullableText(row.requestId()),
                nullableText(row.processorAccountId()),
                row.ownershipVersion(),
                time(row.acquiredAt()),
                time(row.archivedAt()),
                row.archiveReason(),
                row.activeGuard());
    }

    static ChangeProposal changeProposal(ObjectMapper json, RequisitionReadRepository.ChangeRow row) {
        return new ChangeProposal(
                nullableText(row.id()),
                nullableText(row.requestId()),
                row.requestVersion(),
                row.previousRequestVersion(),
                row.previousRequestStatus(),
                node(json, row.proposalJson()),
                row.proposalStatus(),
                nullableText(row.proposedByAccountId()),
                time(row.proposedAt()),
                time(row.decidedAt()),
                nullableText(row.auditEventId()));
    }

    static Followup followup(RequisitionReadRepository.FollowupRow row) {
        return new Followup(
                nullableText(row.sourceRequestId()),
                nullableText(row.sourceDemandId()),
                nullableText(row.latestRequestId()),
                row.version(),
                time(row.updatedAt()));
    }

    static InventoryAsset inventoryAsset(RequisitionReadRepository.InventoryRow row) {
        return new InventoryAsset(
                nullableText(row.id()),
                row.assetCode(),
                row.name(),
                nullableText(row.brandId()),
                row.model(),
                row.version(),
                nullableText(row.categoryId()));
    }

    static PendingReceiptItem pendingReceiptItem(ObjectMapper json, RequisitionHandoverRepository.PendingReceipt row) {
        var facts = row.facts();
        return new PendingReceiptItem(Long.toString(row.id()), Long.toString(row.requestId()), row.requestNo(),
                row.assetSnapshotJson() == null ? null : json.readTree(row.assetSnapshotJson()), row.version(),
                rawTime(facts.deliveredAt()), rawTime(facts.receiptDeadlineAt()), facts.destinationText());
    }

    static ReceiptHandover receiptHandover(RequisitionHandoverRepository.ReceiptFacts facts) {
        return new ReceiptHandover(rawTime(facts.deliveredAt()), rawTime(facts.receiptDeadlineAt()),
                facts.destinationText());
    }

    /**
     * Reassignment processing item assembled from the locked allocation, asset and business lock.
     */
    public record ReassignmentItem(
            String id,
            long version,
            String status,
            long assetVersion,
            long lockVersion,
            String assetCode) {
    }

    /** Warehouse operator candidate row of the reassignment snapshot (a.id, e.name). */
    public record Operator(String id, String name) {
    }

    /**
     * Reassignment inspect exit (JAVA-14c): header/ownership versions plus items and operators.
     * unavailableReason is a conditional key — the legacy LinkedHashMap only put it when an
     * unavailability had been declared (global inclusion is ALWAYS, so NON_NULL freezes it).
     */
    public record ReassignmentSnapshot(
            String id,
            long version,
            long ownershipVersion,
            String processorAccountId,
            List<ReassignmentItem> items,
            List<Operator> operators,
            @JsonInclude(JsonInclude.Include.NON_NULL) String unavailableReason) {
        public ReassignmentSnapshot {
            items = items == null ? null : List.copyOf(items);
            operators = operators == null ? null : List.copyOf(operators);
        }
    }

    private static String nullableText(Object value) {
        return value == null ? null : value.toString();
    }

    private static String time(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC).toString();
    }

    /** Handover clean(): only LocalDateTime converts, every other driver shape passes through. */
    private static Object rawTime(Object value) {
        return value instanceof LocalDateTime timestamp
                ? timestamp.toInstant(ZoneOffset.UTC).toString()
                : value;
    }

    private static JsonNode node(ObjectMapper json, String value) {
        return value == null ? null : json.readTree(value);
    }
}
