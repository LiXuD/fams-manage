package com.fams.proxy;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Typed wire shapes of the cross-domain proxy receipt envelope (JAVA-04), mirroring
 * contracts/fams-core-v1.yaml ProxyConfirmationSnapshot (oneOf, discriminator businessType).
 * Identifiers are strings and stored snapshots stay raw JSON, exactly as the previous
 * Map-based domain projections serialized them.
 */
public final class ProxyViews {
    private ProxyViews() {
    }

    /**
     * The three domain snapshots share the businessType key already present on the wire and
     * constrained by the contract discriminator, so replay resolves the subtype through
     * EXISTING_PROPERTY and stored JSON gains no extra property (JAVA-02 Followup precedent).
     * targetEmployeeId and assetCode are the only fields the orchestrator reads generically.
     */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY,
            property = "businessType", visible = true)
    @JsonSubTypes({
            @JsonSubTypes.Type(value = RequisitionSnapshot.class, name = "REQUISITION"),
            @JsonSubTypes.Type(value = TransferSnapshot.class, name = "TRANSFER"),
            @JsonSubTypes.Type(value = RepairSnapshot.class, name = "REPAIR")})
    public sealed interface ProxySnapshot permits RequisitionSnapshot, TransferSnapshot, RepairSnapshot {
        String businessType();

        String targetEmployeeId();

        String assetCode();
    }

    public record RequisitionSnapshot(
            String businessType,
            String businessId,
            String itemId,
            String requestNo,
            long version,
            long requestVersion,
            long itemVersion,
            String assetId,
            long assetVersion,
            String assetCode,
            String targetEmployeeId,
            String custodyType,
            long lockVersion,
            String processorAccountId,
            long ownershipVersion,
            long demandVersion) implements ProxySnapshot {
    }

    public record TransferSnapshot(
            String businessType,
            String businessId,
            String itemId,
            String requestNo,
            long version,
            long approvedVersion,
            long itemVersion,
            String assetId,
            long assetVersion,
            String assetCode,
            String targetEmployeeId,
            String custodyType,
            String processorAccountId,
            long ownershipVersion,
            long lockVersion,
            JsonNode sourceSnapshot,
            JsonNode targetSnapshot,
            JsonNode parameterSnapshot) implements ProxySnapshot {
    }

    /**
     * Repair keeps the asset-owned return target as a pass-through object: since JAVA-10b it
     * carries the typed AssetRepairPort.ReturnTarget record (whose @JsonProperty names freeze
     * the same eleven camelCase wire keys), while stored snapshots replayed from JSON still
     * deserialize to raw maps. The loan summary stays a raw map: it is produced by an excluded
     * package. deliveredAt stays the raw wire() projection for the same reason.
     */
    public record RepairSnapshot(
            String businessType,
            String businessId,
            String itemId,
            String assetId,
            long version,
            long ownershipVersion,
            String processorAccountId,
            long assetVersion,
            String assetCode,
            String handoverId,
            Object deliveredAt,
            String targetEmployeeId,
            Object target,
            Map<String, Object> loan,
            String approvedTargetId,
            Long lockVersion) implements ProxySnapshot {
        public RepairSnapshot {
            loan = loan == null ? null : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(loan));
        }
    }

    /** Execution results persisted into confirmation rows and result notices. */
    public sealed interface ReceiptResult permits TransferReceiptResult, RequisitionReceiptResult, RepairReceiptResult {
        String targetEmployeeId();
    }

    public record TransferReceiptResult(
            String confirmationId,
            String requestId,
            String itemId,
            String result,
            String assetCode,
            String targetEmployeeId) implements ReceiptResult {
    }

    public record RequisitionReceiptResult(
            String confirmationId,
            String requestId,
            String allocationId,
            String result,
            String targetEmployeeId,
            String assetCode) implements ReceiptResult {
    }

    public record RepairReceiptResult(
            String businessId,
            String repairId,
            String itemId,
            String assetCode,
            String targetEmployeeId,
            String status,
            long version) implements ReceiptResult {
    }

    /** Confirmation responses persisted in idempotency records expose their resource identity. */
    public interface Reply {
        String id();

        long version();
    }

    /**
     * Row projection of fams_proxy_confirmation. DATETIME columns stay the raw JDBC value
     * (LocalDateTime or Timestamp across driver versions) because the previous wire() passed
     * them through untouched; the HTTP mapper renders them exactly as before.
     */
    public record Confirmation(
            String id,
            String businessType,
            String businessId,
            String itemId,
            JsonNode businessSnapshotJson,
            JsonNode evidenceMetadataJson,
            String confirmationStatus,
            long version,
            String previousConfirmationId,
            String observedAssetCode,
            String actualSigner,
            Object actualReceivedAt,
            String cannotConfirmReason,
            String contactRecord,
            Boolean delegatedReceipt,
            String delegationRelationship,
            String delegationBasis,
            String evidenceKind,
            String collectionMethod,
            String manualReason,
            JsonNode evidenceSnapshotJson,
            String creatorAccountId,
            Object submittedAt,
            String approverAccountId,
            String decisionReason,
            Object decidedAt,
            String executorAccountId,
            Object executedAt,
            JsonNode executionResultJson,
            Object createdAt,
            Object updatedAt) implements Reply {
    }

    public record ConfirmationPage(
            List<Confirmation> items, int page, int pageSize, long total, boolean canApprove, boolean canExecute) {
        public ConfirmationPage {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /** Persisted confirmation. The time columns carry the original JDBC values for wire compatibility. */
    public record ConfirmationRow(
            long id,
            String businessType,
            long businessId,
            long itemId,
            String businessSnapshotJson,
            String evidenceMetadataJson,
            String confirmationStatus,
            long version,
            Long previousConfirmationId,
            String observedAssetCode,
            String actualSigner,
            Object actualReceivedAt,
            String cannotConfirmReason,
            String contactRecord,
            Boolean delegatedReceipt,
            String delegationRelationship,
            String delegationBasis,
            String evidenceKind,
            String collectionMethod,
            String manualReason,
            String evidenceSnapshotJson,
            long creatorAccountId,
            Object submittedAt,
            Long approverAccountId,
            String decisionReason,
            Object decidedAt,
            Long executorAccountId,
            Object executedAt,
            String executionResultJson,
            Object createdAt,
            Object updatedAt) {}

    public static Confirmation confirmation(ObjectMapper json, ConfirmationRow row) {
        return new Confirmation(
                Long.toString(row.id()),
                row.businessType(),
                Long.toString(row.businessId()),
                Long.toString(row.itemId()),
                jsonOrNull(json, row.businessSnapshotJson()),
                jsonOrNull(json, row.evidenceMetadataJson()),
                row.confirmationStatus(),
                row.version(),
                java.util.Objects.toString(row.previousConfirmationId(), null),
                row.observedAssetCode(),
                row.actualSigner(),
                row.actualReceivedAt(),
                row.cannotConfirmReason(),
                row.contactRecord(),
                row.delegatedReceipt(),
                row.delegationRelationship(),
                row.delegationBasis(),
                row.evidenceKind(),
                row.collectionMethod(),
                row.manualReason(),
                jsonOrNull(json, row.evidenceSnapshotJson()),
                Long.toString(row.creatorAccountId()),
                row.submittedAt(),
                java.util.Objects.toString(row.approverAccountId(), null),
                row.decisionReason(),
                row.decidedAt(),
                java.util.Objects.toString(row.executorAccountId(), null),
                row.executedAt(),
                jsonOrNull(json, row.executionResultJson()),
                row.createdAt(),
                row.updatedAt());
    }

    private static JsonNode jsonOrNull(ObjectMapper json, String value) {
        return value == null ? null : json.readTree(value);
    }
}
