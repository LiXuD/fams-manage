package com.fams.inventory;

import static com.fams.inventory.InventoryFingerprint.hash;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * Record terminal supplemental evidence under the uploader's existing task lock and transaction.
 */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class InventoryLateEvidencePort {
    private static final Logger LOG = LoggerFactory.getLogger(InventoryLateEvidencePort.class);
    /** Identity of the terminal task locked by the caller. */
    public record Task(long id, String taskStatus, long version) {}

    // Property order is part of the historical snapshot hash.
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonPropertyOrder({"taskId", "terminalStatus", "taskVersion", "observationId", "classificationContext",
        "assetId", "rawObservedAt", "calibratedObservedAt", "receivedAt", "outcome", "facts", "sealedAt",
        "reportSha256", "frozenItem", "acceptedReviewAtTerminal", "acceptedObservationId", "comparisonKind",
        "supplementOnly", "provesOriginalSealCondition"})
    record SnapshotPacket(
            String taskId, String terminalStatus, long taskVersion, String observationId, String classificationContext,
            String assetId, String rawObservedAt, String calibratedObservedAt, String receivedAt, String outcome,
            Object facts, String sealedAt, String reportSha256,
            @JsonInclude(JsonInclude.Include.NON_NULL) Object frozenItem,
            @JsonInclude(JsonInclude.Include.NON_NULL) FindingViews.ReviewState acceptedReviewAtTerminal,
            String acceptedObservationId, String comparisonKind, boolean supplementOnly,
            boolean provesOriginalSealCondition) {}

    private final JdbcTemplate db;
    private final InventoryLateRegistrationRepository registration;
    private final InventorySealSourceRepository sealSources;
    private final ObjectMapper json;

    /**
     * Wires the port. It runs inside the caller's transaction because the late case must commit or
     * roll back together with the observation row that triggered it, so no transaction manager is
     * injected here.
     *
     * @param db writes the late case, todo and late-damage rows
     * @param registration reads observation and seal context under shared locks
     * @param sealSources reads accepted review history and its snapshot columns
     * @param json mapper used to re-read facts_json, to serialize the snapshot packet and to project
     *     the stored review row into its wire shape
     */
    public InventoryLateEvidencePort(JdbcTemplate db, InventoryLateRegistrationRepository registration,
            InventorySealSourceRepository sealSources, ObjectMapper json) {
        this.db = db;
        this.registration = registration;
        this.sealSources = sealSources;
        this.json = json;
    }

    /**
     * Registers one observation that arrived after its task reached a terminal status. The row is
     * supplemental only: it never reopens the sealed report, never proves the original sealing
     * condition and is inserted with the observation's own received_at so the audit timeline stays
     * monotonic. The comparison kind is derived from the frozen or sealed state of the item
     * (TIME_UNVERIFIED, FINDING, NO_ACCEPTED, FACTS_MATCH or FROZEN_CONFLICT) and drives whether an
     * ASSET_ADMIN late-evidence review todo is opened; a DAMAGED condition additionally opens a
     * late-damage row and its own repair todo. An EXPIRED observation or an observation that already
     * has a late case returns without writing, which makes the call idempotent under retries.
     *
     * @param task terminal task identity already locked by the caller's transaction
     * @param observationId id of the freshly inserted fams_inventory_observation row to register
     * @throws IllegalArgumentException when the task is not COMPLETED, CANCELLED or TERMINATED, or
     *     when the observation outcome is neither TIME_REVIEW nor LATE_REVIEW, because only those two
     *     are supplemental evidence for an already closed task
     */
    public void append(Task task, long observationId) {
        if (!List.of("COMPLETED", "CANCELLED", "TERMINATED").contains(task.taskStatus())) {
            throw new IllegalArgumentException("Terminal inventory task required");
        }
        var raw = registration.observation(task.id(), observationId);
        if ("EXPIRED".equals(raw.outcome())) {
            return;
        }
        if (!List.of("TIME_REVIEW", "LATE_REVIEW").contains(raw.outcome())) {
            throw new IllegalArgumentException("Terminal supplemental outcome required");
        }
        if (registration.alreadyRegistered(observationId)) {
            return;
        }
        var report = registration.seal(task.id());
        Long itemId = raw.itemId();
        Long assetId = itemId == null ? null : registration.assetId(task.id(), itemId);
        Object facts = json.readValue(raw.factsJson(), Object.class);
        String reportHash = report == null ? null : report.reportSha256();
        var baseline = acceptedBaseline(itemId, report, task);
        var kind = comparisonKind(raw, itemId, baseline.acceptedId(), task);
        var packet = new SnapshotPacket(Long.toString(task.id()), task.taskStatus(), task.version(),
                Long.toString(observationId), "TERMINAL_TASK_AT_REGISTRATION",
                assetId == null ? null : assetId.toString(), SelectionViews.timeValue(raw.rawObservedAt()),
                SelectionViews.timeValue(raw.calibratedObservedAt()), SelectionViews.timeValue(raw.receivedAt()),
                raw.outcome(), facts, report == null ? null : SelectionViews.timeValue(report.createdAt()),
                reportHash, baseline.frozenItem(), baseline.acceptedReview(), baseline.acceptedId() == null ? null : baseline.acceptedId().toString(),
                kind, true, false);
        String snapshot = json.writeValueAsString(packet);
        LOG.debug("Recording late supplemental evidence rows for task {} observation {}.", task.id(), observationId);
        boolean needsReview =
                !"FACTS_MATCH".equals(kind)
                        || InventoryLatePolicy.requiresRecheck(
                                kind, json.readTree(raw.factsJson()));
        db.update(
                "INSERT INTO"
                    + " fams_inventory_late_case(observation_id,task_id,comparison_kind,needs_review,report_sha256,"
                    + "accepted_observation_id,snapshot_json,snapshot_sha256,created_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?)",
                observationId,
                task.id(),
                kind,
                needsReview,
                reportHash,
                baseline.acceptedId(),
                snapshot,
                hash(snapshot),
                raw.receivedAt());
        if (needsReview) {
            db.update(
                    "INSERT INTO"
                        + " fams_todo(pool_type,assignee_account_id,business_type,business_id,todo_type,todo_status,"
                        + "opened_at)"
                        + " VALUES"
                        + " ('ASSET_ADMIN',NULL,'INVENTORY_LATE',?,'LATE_EVIDENCE_REVIEW','OPEN',?)"
                        + " ON DUPLICATE KEY UPDATE id=id",
                    observationId,
                    raw.receivedAt());
        }
        openLateDamage(assetId, raw, observationId);
    }

    private record AcceptedBaseline(Object frozenItem, FindingViews.ReviewState acceptedReview, Long acceptedId) { }

    private AcceptedBaseline acceptedBaseline(Long itemId, InventoryLateRegistrationRepository.Seal report,
            InventoryLateEvidencePort.Task task) {
        Object frozenItem = null;
        FindingViews.ReviewState acceptedReview = null;
        Long acceptedId = null;
        if (itemId != null) {
            if (report != null) {
                var frozen = registration.sealedItem(task.id(), itemId);
                if (frozen != null) {
                    var snapshot = json.readTree(frozen);
                    frozenItem = json.readValue(frozen, Object.class);
                    if (frozenItem == null) {
                        frozenItem = snapshot;
                    }
                    if ("ACCEPTED".equals(snapshot.path("review").path("review_status").asText())) {
                        acceptedId = Long.valueOf(snapshot.path("review").path("observation_id").asText());
                    }
                }
            } else {
                var review = sealSources.acceptedReview(task.id(), itemId);
                if (review != null) {
                    acceptedId = review.observationId();
                    acceptedReview = FindingViews.normalReviewState(review);
                }
            }
        }
        return new AcceptedBaseline(frozenItem, acceptedReview, acceptedId);
    }

    private String comparisonKind(InventoryLateRegistrationRepository.Observation raw, Long itemId,
            Long acceptedId, InventoryLateEvidencePort.Task task) {
        String kind;
        if ("TIME_REVIEW".equals(raw.outcome())) {
            kind = "TIME_UNVERIFIED";
        } else if (itemId == null) {
            kind = "FINDING";
        } else if (acceptedId == null) {
            kind = "NO_ACCEPTED";
        } else {
            String acceptedHash = registration.factHash(task.id(), acceptedId);
            kind =
                    acceptedHash != null && acceptedHash.equals(raw.factSha256())
                            ? "FACTS_MATCH"
                            : "FROZEN_CONFLICT";
        }
        return kind;
    }

    private void openLateDamage(Long assetId, InventoryLateRegistrationRepository.Observation raw,
            long observationId) {
        if (assetId != null
                && "DAMAGED"
                        .equals(
                                json.readTree(raw.factsJson())
                                        .path("actual")
                                        .path("condition")
                                        .asText())) {
            db.update(
                    "INSERT INTO fams_inventory_late_damage(observation_id,created_at,updated_at)"
                        + " VALUES (?,?,?)",
                    observationId,
                    raw.receivedAt(),
                    raw.receivedAt());
            db.update(
                    "INSERT INTO"
                        + " fams_todo(pool_type,assignee_account_id,business_type,business_id,todo_type,todo_status,"
                        + "opened_at)"
                        + " VALUES"
                        + " ('ASSET_ADMIN',NULL,'INVENTORY_LATE',?,'LATE_DAMAGE_REPAIR','OPEN',?)",
                    observationId,
                    raw.receivedAt());
        }
    }
}
