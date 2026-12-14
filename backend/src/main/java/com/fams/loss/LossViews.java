package com.fams.loss;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import com.fams.asset.AssetLossPort;
import com.fams.loss.LossReadRepository.Event;
import com.fams.loss.LossReadRepository.Recovery;
import com.fams.loss.LossReadRepository.Report;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

/**
 * Typed wire shapes of the loss domain, mirroring contracts/fams-core-v1.yaml.
 * {@link LossReport} is the frozen pre-JAVA-11a LossService.view projection: {@code id} and
 * {@code *_id} columns stringify, DATETIME columns become ISO instants (Timestamp/LocalDateTime
 * driver shapes), DATE becomes a yyyy-MM-dd string, the source snapshot stays raw JSON, and
 * repairId/returnId are always present (explicit null included) while transferId is conditional.
 * {@link LossEvent} keeps the frozen wire() row projection under its original snake_case keys.
 * Conditional keys use NON_NULL; explicit null keys keep default inclusion.
 */
public final class LossViews {
    private LossViews() {
    }

    /**
     * Generic list page envelope for loss endpoints: the page items plus the total count and the
     * requested page number and size echoed back to the caller.
     */
    public record Page<T>(List<T> items, long total, int page, int pageSize) {
        /**
         * Defensively copies the item list so the published page cannot be mutated afterwards;
         * an explicit null list is preserved to keep the wire shape unchanged.
         */
        public Page {
            items = items == null ? null : List.copyOf(items);
        }
    }

    /** fams_loss_report header row; the shape stored in every non-recovery loss receipt. */
    public record LossReport(
            String id,
            String assetId,
            String creatorAccountId,
            long version,
            long assetVersion,
            String status,
            String lastSeenAt,
            String lastLocation,
            String circumstances,
            String processorAccountId,
            long ownershipVersion,
            String recoveredAt,
            String confirmedLostAt,
            String lastFollowUpAt,
            String nextReviewDate,
            JsonNode source,
            String repairId,
            String returnId,
            @JsonInclude(JsonInclude.Include.NON_NULL) String transferId) {
    }

    /** Loss report after a recovery-request receipt: view keys plus the three recovery keys. */
    public record LossReportWithRecovery(
            String id,
            String assetId,
            String creatorAccountId,
            long version,
            long assetVersion,
            String status,
            String lastSeenAt,
            String lastLocation,
            String circumstances,
            String processorAccountId,
            long ownershipVersion,
            String recoveredAt,
            String confirmedLostAt,
            String lastFollowUpAt,
            String nextReviewDate,
            JsonNode source,
            String repairId,
            String returnId,
            @JsonInclude(JsonInclude.Include.NON_NULL) String transferId,
            String recoveryId,
            long recoveryVersion,
            String recoveryStatus) {
    }

    /** get() header detail; every extra key is always present, nulls included. */
    public record LossDetail(
            String id,
            String assetId,
            String creatorAccountId,
            long version,
            long assetVersion,
            String status,
            String lastSeenAt,
            String lastLocation,
            String circumstances,
            String processorAccountId,
            long ownershipVersion,
            String recoveredAt,
            String confirmedLostAt,
            String lastFollowUpAt,
            String nextReviewDate,
            JsonNode source,
            String repairId,
            String returnId,
            @JsonInclude(JsonInclude.Include.NON_NULL) String transferId,
            Long lockVersion,
            boolean photosAvailable,
            List<LossService.Photo> photos,
            List<LossEvent> history,
            long historyTotal,
            JsonNode confirmation,
            AssetLossPort.RecoveryView recoveryAsset,
            List<LossRecovery> recoveries,
            long recoveriesTotal,
            ReportActions actions) {
        /**
         * Defensively copies the photos, history and recovery lists so the published detail cannot
         * be mutated afterwards; explicit null lists are preserved to keep the wire shape.
         */
        public LossDetail {
            photos = photos == null ? null : List.copyOf(photos);
            history = history == null ? null : List.copyOf(history);
            recoveries = recoveries == null ? null : List.copyOf(recoveries);
        }
    }

    /** Header-detail action matrix; keys mirror the pre-typing actions LinkedHashMap. */
    public record ReportActions(
            boolean recoverOriginal,
            boolean requestRecovery,
            boolean confirmLost,
            boolean followUp,
            boolean decide,
            boolean cancel,
            boolean addPhoto,
            boolean claim,
            boolean search,
            boolean recoverFactory,
            boolean requestFactoryRecovery,
            boolean recoverInternalRepair,
            boolean requestInternalRepairRecovery,
            boolean requestScrap) {
    }

    /**
     * fams_loss_event history row. The frozen wire() projection renamed nothing, so the
     * original snake_case keys stay on the wire (JAVA-02 RepairFollowupSource precedent);
     * {@code id}/{@code *_id} are stringified, versions stay numbers and detail_json is the
     * raw LONGTEXT JSON string.
     */
    public record LossEvent(
            @JsonProperty("id") String id,
            @JsonProperty("report_id") String reportId,
            @JsonProperty("action") String action,
            @JsonProperty("before_version") long beforeVersion,
            @JsonProperty("after_version") long afterVersion,
            @JsonProperty("actor_account_id") String actorAccountId,
            @JsonProperty("actor_username") String actorUsername,
            @JsonProperty("actor_role") String actorRole,
            @JsonProperty("detail_json") String detailJson,
            @JsonProperty("occurred_at") String occurredAt) {
    }

    /** One fams_loss_recovery attempt row inside the header detail. */
    public record LossRecovery(
            String id,
            long version,
            long assetVersion,
            String status,
            String creatorAccountId,
            String processorAccountId,
            long ownershipVersion,
            JsonNode request,
            JsonNode approval,
            JsonNode execution,
            RecoveryActions actions) {
    }

    /** Per-recovery action matrix; keys mirror the pre-typing Map.of (order never contractual). */
    public record RecoveryActions(
            boolean decide, boolean cancel, boolean claim, boolean execute) {
    }

    /** registerPhoto receipt stored under the PHOTO operation (LossPhotoReply contract shape). */
    public record PhotoReceipt(String id, String objectId, long version) {
    }

    /** download-grant reply assembled by the controller from the signer's Grant. */
    public record PhotoGrant(String url, long expiresAtEpochSecond) {
    }

    static LossReport lossReport(ObjectMapper json, Report row) {
        var recoveryTree = row.recoverySnapshotJson() == null ? null : json.readTree(row.recoverySnapshotJson());
        var repair = recoveryTree == null ? null : recoveryTree.get("repairId");
        var linkedReturn = recoveryTree == null ? null : recoveryTree.get("returnId");
        var linkedTransfer = recoveryTree == null ? null : recoveryTree.get("transferId");
        return new LossReport(
                Long.toString(row.id()), Long.toString(row.assetId()), Long.toString(row.creatorAccountId()),
                row.version(), row.assetVersion(), row.reportStatus(),
                instantText(row.lastSeenAt()), row.lastLocation(), row.circumstances(),
                Objects.toString(row.processorAccountId(), null),
                row.ownershipVersion(), instantText(row.recoveredAt()), instantText(row.confirmedLostAt()),
                instantText(row.lastFollowUpAt()), Objects.toString(row.nextReviewDate(), null),
                json.readTree(row.sourceSnapshotJson()), repair == null ? null : repair.asText(),
                linkedReturn == null ? null : linkedReturn.asText(),
                linkedTransfer == null ? null : linkedTransfer.asText());
    }

    private static String instantText(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC).toString();
    }

    /** Copy of a loss report with an explicit repairId (the recoverToRepair receipt override). */
    static LossReport withRepairId(LossReport base, String repairId) {
        return new LossReport(
                base.id(),
                base.assetId(),
                base.creatorAccountId(),
                base.version(),
                base.assetVersion(),
                base.status(),
                base.lastSeenAt(),
                base.lastLocation(),
                base.circumstances(),
                base.processorAccountId(),
                base.ownershipVersion(),
                base.recoveredAt(),
                base.confirmedLostAt(),
                base.lastFollowUpAt(),
                base.nextReviewDate(),
                base.source(),
                repairId,
                base.returnId(),
                base.transferId());
    }

    static LossReportWithRecovery lossReportWithRecovery(
            ObjectMapper json, Report row, String recoveryId, long recoveryVersion,
            String recoveryStatus) {
        var base = lossReport(json, row);
        return new LossReportWithRecovery(
                base.id(),
                base.assetId(),
                base.creatorAccountId(),
                base.version(),
                base.assetVersion(),
                base.status(),
                base.lastSeenAt(),
                base.lastLocation(),
                base.circumstances(),
                base.processorAccountId(),
                base.ownershipVersion(),
                base.recoveredAt(),
                base.confirmedLostAt(),
                base.lastFollowUpAt(),
                base.nextReviewDate(),
                base.source(),
                base.repairId(),
                base.returnId(),
                base.transferId(),
                recoveryId,
                recoveryVersion,
                recoveryStatus);
    }

    static LossDetail lossDetail(
            LossReport base, Long lockVersion, boolean photosAvailable, List<LossService.Photo> photos,
            List<LossEvent> history, long historyTotal, JsonNode confirmation,
            AssetLossPort.RecoveryView recoveryAsset, List<LossRecovery> recoveries,
            long recoveriesTotal, ReportActions actions) {
        return new LossDetail(
                base.id(),
                base.assetId(),
                base.creatorAccountId(),
                base.version(),
                base.assetVersion(),
                base.status(),
                base.lastSeenAt(),
                base.lastLocation(),
                base.circumstances(),
                base.processorAccountId(),
                base.ownershipVersion(),
                base.recoveredAt(),
                base.confirmedLostAt(),
                base.lastFollowUpAt(),
                base.nextReviewDate(),
                base.source(),
                base.repairId(),
                base.returnId(),
                base.transferId(),
                lockVersion,
                photosAvailable,
                photos,
                history,
                historyTotal,
                confirmation,
                recoveryAsset,
                recoveries,
                recoveriesTotal,
                actions);
    }

    /** Formats the history event using the existing snake_case wire field names. */
    static LossEvent lossEvent(Event row) {
        return new LossEvent(
                Long.toString(row.id()), Long.toString(row.reportId()), row.action(),
                row.beforeVersion(), row.afterVersion(), Long.toString(row.actorAccountId()),
                row.actorUsername(), row.actorRole(), row.detailJson(), instantText(row.occurredAt()));
    }

    /** Includes per-actor actions calculated by the loss service. */
    static LossRecovery lossRecovery(ObjectMapper json, Recovery row, RecoveryActions actions) {
        return new LossRecovery(
                Long.toString(row.id()), row.version(), row.assetVersion(), row.recoveryStatus(),
                Long.toString(row.creatorAccountId()), Objects.toString(row.processorAccountId(), null),
                row.ownershipVersion(), json.readTree(row.requestSnapshotJson()),
                row.approvalSnapshotJson() == null ? null : json.readTree(row.approvalSnapshotJson()),
                row.executionSnapshotJson() == null ? null : json.readTree(row.executionSnapshotJson()),
                actions);
    }
}
