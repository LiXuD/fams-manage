package com.fams.inventory;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.inventory.InventorySelectionRepository.Observation;
import com.fams.inventory.InventorySelectionRepository.Review;
import com.fams.inventory.InventoryTaskRepository.Item;
import com.fams.inventory.InventoryTaskRepository.Task;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Validate durable acceptance lineage without changing a review or inventing an observation. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY, noRollbackFor = InventoryFailure.class)
public class InventorySealEvidence {
    private final InventorySealSourceRepository sources;
    private final InventorySelectionRepository selection;
    private final ObjectMapper json;
    private final InventoryDifferenceService differences;

    /**
     * Wires the read-only lineage validator. It holds no state of its own and reuses the difference
     * service purely for its {@code requiredDimensions} derivation, so the sealing check and the
     * review-time preparation always agree on which dimensions an observation owes.
     *
     * @param sources repository for seal-specific lineage reads
     * @param selection repository for shared observations, subject states and dispositions
     * @param json mapper used to re-read stored snapshots and to compute the movement digest
     * @param differences source of the authoritative required-dimension derivation
     */
    public InventorySealEvidence(
            InventorySealSourceRepository sources,
            InventorySelectionRepository selection,
            ObjectMapper json,
            InventoryDifferenceService differences) {
        this.sources = sources;
        this.selection = selection;
        this.json = json;
        this.differences = differences;
    }

    /**
     * Proves that one item's stored review lineage still supports the conclusion about to be sealed,
     * without writing anything. A NOT_OBSERVED review must have a stored unobserved reason and only
     * EXPIRED observations; any other review must be ACCEPTED with a verified observation time and
     * must be traceable either to a closed NORMAL subject with an unmoved physical snapshot, or to a
     * SELECTED/ACCEPTED selection-event pair whose movement digest still equals the live asset
     * context. Every non-selected observation of the item must additionally carry a disposition for
     * the selected review version, and all its subjects must be CLOSED or TRANSFERRED.
     *
     * @param task locked fams_inventory_task row supplying the task id for the dimension derivation
     * @param item locked fams_inventory_item row whose snapshot_json and recheck_generation are
     *     compared against the live asset context
     * @param review fams_inventory_item_review row of the current recheck generation, null when the
     *     item was never reviewed
     * @param context live asset context and movement list read through the asset review port, null
     *     when the asset card is no longer available
     * @throws InventoryFailure with a 409 status and one of the INVENTORY_SEAL_* codes when any part
     *     of the lineage is missing, stale or contradictory
     */
    public void validate(Task task, Item item, Review review, AssetInventoryReviewPort.Context context) {
        if (review == null) {
            fail("INVENTORY_SEAL_REVIEW_REQUIRED");
        }
        if (context == null) {
            fail("INVENTORY_SEAL_ASSET_UNAVAILABLE");
        }
        var raw = selection.observations(task.id(), item.id(), item.recheckGeneration());
        if ("NOT_OBSERVED".equals(review.reviewStatus())) {
            if (!sources.hasUnobservedReason(task.id(), item.id(), item.recheckGeneration())
                    || raw.stream().anyMatch(row -> !"EXPIRED".equals(row.outcome()))) {
                fail("INVENTORY_SEAL_UNOBSERVED_EVIDENCE_CHANGED");
            }
            return;
        }
        if (!"ACCEPTED".equals(review.reviewStatus()) || review.verifiedObservedAt() == null) {
            fail("INVENTORY_SEAL_ACCEPTANCE_REQUIRED");
        }
        var selected = raw.stream()
                .filter(row -> Objects.equals(row.id(), review.observationId()))
                .findFirst()
                .orElseThrow(() -> new InventoryFailure(409, "INVENTORY_SEAL_OBSERVATION_REQUIRED"));
        if (!List.of("ACCEPTED", "DIFFERENCE_REVIEW", "CONFLICT_REVIEW", "OLD_ASSIGNMENT_REVIEW", "TIME_REVIEW")
                .contains(selected.outcome())) {
            fail("INVENTORY_SEAL_OBSERVATION_INELIGIBLE");
        }
        var selectedVersion = acceptedSelectionVersion(item, review, selected, context);
        // Receipt-time acceptance validated retention. Seal wall time must not expire that history.
        for (var observation : raw) {
            if (List.of("DUPLICATE", "EXPIRED").contains(observation.outcome())) {
                continue;
            }
            if (!Objects.equals(observation.id(), review.observationId())
                    && (selectedVersion == null
                        || !selection.hasCounterDisposition(observation.id(), review.observationId(), selectedVersion))) {
                fail("INVENTORY_SEAL_UNDECIDED_EVIDENCE");
            }
            subjects(task, observation);
        }
    }

    private Long acceptedSelectionVersion(Item item, Review review, Observation selected,
            AssetInventoryReviewPort.Context context) {
        var event = sources.event(item.id(), item.recheckGeneration(), review.version(), "ACCEPTED");
        Long selectedVersion = null;
        if (event == null) {
            normal(item, review, selected, context);
        } else {
            selectedVersion = review.version() - 1;
            var predecessor = sources.event(item.id(), item.recheckGeneration(), selectedVersion, "SELECTED");
            if (predecessor == null
                    || !Objects.equals(predecessor.observationId(), review.observationId())
                    || !Objects.equals(event.observationId(), review.observationId())
                    || !event.verifiedObservedAt().equals(review.verifiedObservedAt())
                    || !Objects.equals(event.movementDigest(), predecessor.movementDigest())
                    || !digest(context).equals(event.movementDigest())) {
                fail("INVENTORY_SEAL_ACCEPTED_CONTEXT_CHANGED");
            }
        }
        return selectedVersion;
    }

    /** Historical and itemless obligations remain independently visible and nonwaivable. */
    public void subjects(Task task, Observation observation) {
        subjects(task, observation.id(), new InventoryDifferenceService.DimensionEvidence(
                observation.itemId(), observation.recheckGeneration(), observation.outcome(),
                observation.receiptJson(), observation.factsJson()));
    }

    void subjects(Task task, long observationId, InventoryDifferenceService.DimensionEvidence observation) {
        if (List.of("DUPLICATE", "EXPIRED").contains(observation.outcome())) {
            return;
        }
        if (observation.itemId() == null && "TIME_REVIEW".equals(observation.outcome())
                && !sources.hasItemlessRecollection(observationId)) {
            fail("INVENTORY_SEAL_ITEMLESS_TIME_AND_FINDING_REQUIRED");
        }
        var rows = selection.subjectStates(observationId);
        var publishedAt = task.publishedAt() == null ? null : task.publishedAt().toInstant(java.time.ZoneOffset.UTC);
        var required = differences.requiredDimensions(task.id(), publishedAt, observation);
        if (!rows.stream().map(InventorySelectionRepository.SubjectState::dimension)
                        .collect(java.util.stream.Collectors.toSet()).containsAll(required)
                || rows.stream().anyMatch(row -> !List.of("CLOSED", "TRANSFERRED").contains(row.subjectStatus()))) {
            fail("INVENTORY_SEAL_UNRESOLVED_DIMENSIONS");
        }
    }

    private void normal(Item item, Review review, Observation observation, AssetInventoryReviewPort.Context context) {
        if (!"ACCEPTED".equals(observation.outcome()) || observation.calibratedObservedAt() == null
                || !observation.calibratedObservedAt().equals(review.verifiedObservedAt())
                || !context.movements().isEmpty()
                || !physical(json.readTree(item.snapshotJson())).equals(physical(json.readTree(context.snapshotJson())))) {
            fail("INVENTORY_SEAL_NORMAL_CONTEXT_CHANGED");
        }
        if (!sources.hasNormalAcceptance(observation.id())) {
            fail("INVENTORY_SEAL_NORMAL_LINEAGE_REQUIRED");
        }
    }

    private Map<String, Object> physical(tools.jackson.databind.JsonNode snapshot) {
        var result = new java.util.TreeMap<String, Object>();
        for (String field :
                List.of(
                        "locationId",
                        "custodyType",
                        "responsibleEmployeeId",
                        "departmentResponsibleEmployeeId",
                        "usingOrganizationId",
                        "owningOrganizationId",
                        "lifecycle",
                        "exception",
                        "warehouseId")) {
            var node = snapshot.path(field);
            result.put(field, node.isMissingNode() || node.isNull() ? null : node.asText());
        }
        return result;
    }

    private String digest(AssetInventoryReviewPort.Context context) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            (json.writeValueAsString(
                                                                    physical(
                                                                            json.readTree(
                                                                                    context
                                                                                            .snapshotJson())))
                                                            + "\n"
                                                            + json.writeValueAsString(
                                                                    context.movements()))
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void fail(String code) {
        throw new InventoryFailure(409, code);
    }
}
