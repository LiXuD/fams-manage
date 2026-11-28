package com.fams.inbound;

import com.fams.attachment.AttachmentReadService.ListedAttachment;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fams.attachment.AttachmentIntake;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Typed wire shapes of the inbound domain HTTP exits, mirroring the frozen pre-JAVA-15 row
 * projections of {@code InboundService.receipt}/{@code item}/{@code acceptance} and the
 * {@code InboundReassignmentService} snapshots. Identifier columns stringify through the same
 * {@code Long.toString}/{@code toString} calls the pre-batch maps performed; DATETIME values
 * surface as UTC ISO instants, DATE values as yyyy-MM-dd strings; conditional keys (the legacy
 * putTime/putOptional guarded puts) are frozen with {@code @JsonInclude(NON_NULL)} because the
 * global mapper (JsonConfiguration) has inclusion ALWAYS and otherwise emits them as explicit
 * nulls. Key sets, value shapes and id stringification replicate the previous Map assemblies
 * verbatim; the pre-batch HashMap/Map.of key order was never stable and stays non-contractual.
 */
public final class InboundViews {
    private InboundViews() {
    }

    /** Responses persisted in fams_idempotency_record expose the receipt resource version. */
    public sealed interface Reply permits Receipt, AcceptResult {
        /**
         * Returns the receipt resource version an idempotent replay must compare against.
         *
         * @return receipt version carried by this reply
         */
        long version();
    }

    /** Generic list page envelope: page items plus total count and the requested page parameters. */
    public record Page<T>(List<T> items, long total, int page, int pageSize) {
        /**
         * Defensively copies the item list so the published page cannot be mutated afterwards;
         * an explicit null list is preserved to keep the wire shape unchanged.
         */
        public Page {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /** Account identity projection: stringified account id with the username snapshot. */
    public record Identity(String id, String username) {
    }

    /** Versioned entity reference: stringified id plus the optimistic version. */
    public record Ref(String id, long version) {
    }

    /** Frozen inbound parameter snapshot: the parameter version with the business date, review
     *  timezone and the three deadline workday budgets copied onto the receipt. */
    public record Snapshot(
            String parameterVersionId,
            String businessDate,
            String timezone,
            long adminDecisionDeadlineWorkdays,
            long warehouseClaimDeadlineWorkdays,
            long warehouseFirstExecutionDeadlineWorkdays) {
    }

    /** Asset code and name snapshot frozen onto the receipt item at creation time. */
    public record AssetSnapshot(String assetCode, String assetName) {
    }

    /** Warehouse and location snapshot pair, both projected from a {code,name} map. */
    public record TargetSnapshot(String code, String name) {
    }

    /** businessLock: conditional key, only present while the item's lock row exists. */
    public record BusinessLock(
            String assetId,
            String businessType,
            String businessId,
            String businessItemId,
            long lockVersion,
            String acquiredAt) {
    }

    /** Storage custody projection: custody type with versioned warehouse and location refs. */
    public record StorageCustody(String custodyType, Ref warehouse, Ref location) {
    }

    /** notes is a legacy putOptional guarded key (explicit presence only when the row has text). */
    public record Acceptance(
            String id,
            String receiptItemId,
            String assetId,
            Identity acceptedBy,
            String acceptedAt,
            String businessDate,
            long receiptVersionBefore,
            long assetVersionBefore,
            long assetVersionAfter,
            long lockVersion,
            String observedAssetCode,
            StorageCustody storageCustody,
            @JsonInclude(JsonInclude.Include.NON_NULL) String notes) {
    }

    /**
     * Receipt line projection: execution status, asset and target references with their frozen
     * snapshots, plus the conditional businessLock and acceptance keys (NON_NULL-guarded legacy
     * puts).
     */
    public record Item(
            String id,
            String executionStatus,
            Ref asset,
            AssetSnapshot assetSnapshot,
            Ref targetWarehouse,
            Ref targetLocation,
            TargetSnapshot warehouseSnapshot,
            TargetSnapshot locationSnapshot,
            @JsonInclude(JsonInclude.Include.NON_NULL) BusinessLock businessLock,
            @JsonInclude(JsonInclude.Include.NON_NULL) Acceptance acceptance) {
    }

    /** One approved line of a decision scope: the receipt item with its approved asset, warehouse
     *  and location references and versions. */
    public record ScopeItem(String receiptItemId, Ref asset, Ref targetWarehouse, Ref targetLocation) {
    }

    /** Decision scope: the receipt version the decision was made against plus its approved lines. */
    public record Scope(long receiptVersion, List<ScopeItem> items) {
        /**
         * Defensively copies the scope item list so the published scope cannot be mutated
         * afterwards; an explicit null list is preserved to keep the wire shape unchanged.
         */
        public Scope {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /** comment is a legacy putOptional guarded key inside the decision object. */
    public record Decision(
            String id,
            String result,
            long decidedReceiptVersion,
            Identity decidedBy,
            String decidedAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String comment,
            Scope scope) {
    }

    /** archivedAt is a legacy putTime guarded key inside the currentProcessor object. */
    public record CurrentProcessor(
            Identity processor,
            String claimedAt,
            long ownershipVersion,
            @JsonInclude(JsonInclude.Include.NON_NULL) String archivedAt) {
    }

    /**
     * factoryReplacement origin projection. sourceId stays the raw JDBC value: the pre-batch map
     * put it through untouched (no toString), so the driver shape must not be normalised here.
     */
    public record FactoryReplacement(
            Object sourceId,
            String originalAssetId,
            String replacementAssetId,
            String repairId,
            String roundId) {
    }

    /**
     * get/create/update/submit/cancel/decision/claim/reassign body. Every putTime/putOptional
     * guarded column of the pre-batch HashMap is a NON_NULL component; the remaining components
     * were always put and stay explicitly present, nulls included.
     */
    public record Receipt(
            String id,
            String receiptNumber,
            String status,
            String businessDate,
            Identity createdBy,
            String createdAt,
            long version,
            String parameterVersionId,
            Snapshot snapshot,
            List<Item> items,
            @JsonInclude(JsonInclude.Include.NON_NULL) FactoryReplacement factoryReplacement,
            @JsonInclude(JsonInclude.Include.NON_NULL) String submittedAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String adminDecisionDueAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String warehouseClaimDueAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String warehouseFirstExecutionDueAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String cancelledAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String completedAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String notes,
            @JsonInclude(JsonInclude.Include.NON_NULL) String cancellationReason,
            @JsonInclude(JsonInclude.Include.NON_NULL) Decision decision,
            @JsonInclude(JsonInclude.Include.NON_NULL) CurrentProcessor currentProcessor)
            implements Reply {
        /**
         * Defensively copies the item list so the published receipt cannot be mutated afterwards;
         * an explicit null list is preserved to keep the wire shape unchanged.
         */
        public Receipt {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /** Asset state projected after accept: lifecycle/exception/cardStage plus current custody. */
    public record AcceptedAsset(
            String id,
            String assetCode,
            String lifecycle,
            String exception,
            String cardStage,
            long version,
            StorageCustody currentCustody,
            String inboundBusinessDate) {
    }

    /** accept exit body: the three always-present receipt/item/asset keys. */
    public record AcceptResult(Receipt receipt, Item item, AcceptedAsset asset) implements Reply {
        @Override
        public long version() {
            return receipt.version();
        }
    }

    /**
     * Reassignment inspect line: receipt item identity and status with the asset, warehouse and
     * location versions an executor must match when reassigning.
     */
    public record ReassignmentItem(
            String id,
            long version,
            String status,
            long assetVersion,
            long lockVersion,
            String assetCode,
            String warehouseId,
            String locationId) {
    }

    /** Candidate reassignment target operator: account id and display name. */
    public record Operator(String id, String name) {
    }

    /**
     * Reassignment inspect exit: unavailableReason is a conditional key — the pre-batch
     * LinkedHashMap only put it when the current ownership had declared unavailability
     * (global inclusion is ALWAYS, so NON_NULL freezes it, JAVA-14c precedent).
     */
    public record ReassignmentSnapshot(
            String id,
            long version,
            long ownershipVersion,
            String processorAccountId,
            List<ReassignmentItem> items,
            List<Operator> operators,
            @JsonInclude(JsonInclude.Include.NON_NULL) String unavailableReason) {
        /**
         * Defensively copies the item and operator lists so the published snapshot cannot be
         * mutated afterwards; explicit null lists are preserved to keep the wire shape unchanged.
         */
        public ReassignmentSnapshot {
            items = items == null ? null : List.copyOf(items);
            operators = operators == null ? null : List.copyOf(operators);
        }
    }

    /** declareUnavailable exit and stored receipt: the two pre-batch Map.of keys. */
    public record UnavailabilityResult(String receiptId, boolean recorded) {
    }

    /** upload/correct 201 receipt: six keys exactly as the pre-batch Map.of assembly. */
    public record AttachmentReceipt(
            String objectId,
            String filename,
            String contentType,
            long sizeBytes,
            String scanStatus,
            long businessVersion) {
    }

    /** Envelope of the attachment list exit (pre-batch {@code Map.of("items", ...)}). */
    public record AttachmentListPage(List<AttachmentEvidence> items) {
        /**
         * Defensively copies the evidence list so the published page cannot be mutated
         * afterwards; an explicit null list is preserved to keep the wire shape unchanged.
         */
        public AttachmentListPage {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /**
     * Alias row of {@code AttachmentReadService.list} for INBOUND. createdAt keeps the raw JDBC
     * value (Timestamp or LocalDateTime across drivers), mirroring the ProxyConfirmationViews
     * AttachmentEvidence precedent; the three revision keys are nullable and stay explicitly
     * present on the wire, as the queryForList map always carried them.
     */
    public record AttachmentEvidence(
            String objectId,
            String filename,
            String contentType,
            long sizeBytes,
            String scanStatus,
            long businessVersion,
            Object createdAt,
            long revisionNumber,
            String previousObjectId,
            String correctionReason,
            String nextObjectId) {
    }

    /** Download grant: the two fields issued by AttachmentReadService.grant. */
    public record DownloadGrant(String url, long expiresAtEpochSecond) {
    }

    static Identity identity(long accountId, String username) {
        return new Identity(Long.toString(accountId), username);
    }

    static Ref ref(long id, long version) {
        return new Ref(Long.toString(id), version);
    }

    static StorageCustody storage(long warehouseId, long warehouseVersion,
            long locationId, long locationVersion) {
        return new StorageCustody("STORAGE", ref(warehouseId, warehouseVersion),
                ref(locationId, locationVersion));
    }

    /** Receipt document assembly; the caller loads every row in the frozen pre-batch read order. */
    static Receipt receipt(InboundTransitionRepository.ReceiptHeader row, List<Item> items,
            InboundTransitionRepository.Replacement origin, InboundTransitionRepository.ReceiptDecision decision,
            List<InboundTransitionRepository.DecisionScope> scopeRows, InboundTransitionRepository.ReceiptOwner owner) {
        String parameterVersionId = Long.toString(row.parameterVersionId());
        String businessDate = row.businessDate().toString();
        return new Receipt(
                Long.toString(row.id()),
                row.receiptNo(),
                row.receiptStatus(),
                businessDate,
                identity(row.creatorAccountId(), row.creatorUsernameSnapshot()),
                time(row.createdAt()),
                row.version(),
                parameterVersionId,
                new Snapshot(parameterVersionId, businessDate, row.timezoneSnapshot(),
                        row.adminDecisionDeadlineWorkdays(), row.warehouseClaimDeadlineWorkdays(),
                        row.warehouseFirstExecutionDeadlineWorkdays()),
                items,
                origin == null ? null : new FactoryReplacement(origin.sourceId(),
                        Long.toString(origin.originalAssetId()), Long.toString(origin.assetId()),
                        Long.toString(origin.repairId()), Long.toString(origin.roundId())),
                time(row.submittedAt()),
                time(row.adminDecisionDueAt()),
                time(row.warehouseClaimDueAt()),
                time(row.warehouseFirstExecutionDueAt()),
                time(row.cancelledAt()),
                time(row.completedAt()),
                row.notes(),
                row.cancellationReason(),
                decision == null ? null : decision(decision, scopeRows),
                owner == null ? null : new CurrentProcessor(
                        identity(owner.processorAccountId(), owner.processorUsernameSnapshot()),
                        time(owner.acquiredAt()),
                        owner.ownershipVersion(),
                        time(owner.archivedAt())));
    }

    private static String time(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC).toString();
    }

    /** Item row with its optional lock/acceptance rows; both were guarded conditional puts. */
    static Item item(InboundTransitionRepository.ReceiptItem row, InboundTransitionRepository.ItemLock lock,
            InboundTransitionRepository.ItemAcceptance acceptance) {
        return new Item(
                Long.toString(row.id()),
                row.executionStatus(),
                ref(row.assetId(), row.assetVersionSnapshot()),
                new AssetSnapshot(row.assetCodeSnapshot(), row.assetNameSnapshot()),
                ref(row.targetWarehouseId(), row.warehouseVersionSnapshot()),
                ref(row.targetLocationId(), row.locationVersionSnapshot()),
                new TargetSnapshot(row.warehouseCodeSnapshot(),
                        row.warehouseNameSnapshot()),
                new TargetSnapshot(row.locationCodeSnapshot(),
                        row.locationNameSnapshot()),
                lock == null ? null : new BusinessLock(
                        Long.toString(lock.assetId()),
                        "INBOUND",
                        Long.toString(lock.businessId()),
                        Long.toString(lock.businessItemId()),
                        lock.lockVersion(),
                        time(lock.acquiredAt())),
                acceptance == null ? null : acceptance(acceptance));
    }

    static Acceptance acceptance(InboundTransitionRepository.ItemAcceptance row) {
        return new Acceptance(
                Long.toString(row.id()),
                Long.toString(row.receiptItemId()),
                Long.toString(row.assetId()),
                identity(row.acceptedByAccountId(), row.acceptedByUsernameSnapshot()),
                time(row.acceptedAt()),
                row.businessDate().toString(),
                row.receiptVersionBefore(),
                row.assetVersionBefore(),
                row.assetVersionAfter(),
                row.lockVersion(),
                row.observedAssetCode(),
                storage(row.storageWarehouseId(), row.warehouseVersionAtAcceptance(),
                        row.storageLocationId(), row.locationVersionAtAcceptance()),
                row.notes());
    }

    static ScopeItem scope(InboundTransitionRepository.DecisionScope row) {
        return new ScopeItem(
                Long.toString(row.receiptItemId()),
                ref(row.approvedAssetId(), row.approvedAssetVersion()),
                ref(row.approvedWarehouseId(), row.approvedWarehouseVersion()),
                ref(row.approvedLocationId(), row.approvedLocationVersion()));
    }

    static Decision decision(InboundTransitionRepository.ReceiptDecision row,
            List<InboundTransitionRepository.DecisionScope> scopeRows) {
        return new Decision(
                Long.toString(row.id()),
                row.decisionResult(),
                row.receiptVersionBefore(),
                identity(row.decidedByAccountId(), row.decidedByUsernameSnapshot()),
                time(row.decidedAt()),
                row.commentText(),
                new Scope(row.receiptVersionBefore(),
                        scopeRows.stream().map(InboundViews::scope).toList()));
    }

    static AcceptedAsset acceptedAsset(InboundTransitionRepository.AcceptedAssetRow asset, long warehouseVersion,
            long locationVersion, long assetId) {
        return new AcceptedAsset(
                Long.toString(assetId),
                asset.assetCode(),
                asset.lifecycleStatus(),
                asset.exceptionStatus(),
                asset.cardStage(),
                asset.version(),
                storage(asset.storageWarehouseId(), warehouseVersion,
                        asset.currentLocationId(), locationVersion),
                asset.inboundBusinessDate().toString());
    }


    static AttachmentEvidence attachmentEvidence(ListedAttachment row) {
        return new AttachmentEvidence(row.objectId(), row.filename(), row.contentType(), row.sizeBytes(),
                row.scanStatus(), row.businessVersion(), row.createdAt(), row.revisionNumber(),
                row.previousObjectId(), row.correctionReason(), row.nextObjectId());
    }

    static AttachmentReceipt attachmentReceipt(AttachmentIntake.QuarantinedAttachment result,
            String filename, long version) {
        return new AttachmentReceipt(
                result.file().id().toString(),
                filename,
                result.format().mime(),
                result.file().size(),
                result.scanResult().name(),
                version + 1);
    }
}
