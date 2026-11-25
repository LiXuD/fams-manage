package com.fams.inventory;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.repair.InventoryRepairPort;
import com.fams.transfer.InventoryTransferPort;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Each dimension competes independently; a joint action commits every version or none. */
@Service
@Profile("fams-product")
public class InventoryDifferenceService {
    private static final Logger LOG = LoggerFactory.getLogger(InventoryDifferenceService.class);
    private final JdbcTemplate db;
    private final InventoryTaskRepository tasks;
    private final ObjectMapper json;
    private final RequisitionActorContext actors;
    private final AssetInventoryReviewPort assets;
    private final InventoryTransferPort transfers;
    private final InventoryRepairPort repairs;
    private final Clock clock;

    public InventoryDifferenceService(
            JdbcTemplate db,
            InventoryTaskRepository tasks,
            ObjectMapper json,
            RequisitionActorContext actors,
            AssetInventoryReviewPort assets,
            InventoryTransferPort transfers,
            InventoryRepairPort repairs,
            Clock clock) {
        this.db = db;
        this.tasks = tasks;
        this.json = json;
        this.actors = actors;
        this.assets = assets;
        this.transfers = transfers;
        this.repairs = repairs;
        this.clock = clock;
    }

    /** The difference list exit has no total without its COUNT row. */
    private static final String TOTAL_REQUIRED = "INVENTORY_DIFFERENCE_TOTAL_REQUIRED";

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SelectionViews.DifferencePage list(Actor actor, long taskId, int page, int size) {
        admin(actor);
        task(taskId);
        var rows =
                db.queryForList(
                        "SELECT s.*,o.client_event_id FROM fams_inventory_review_subject s JOIN"
                            + " fams_inventory_observation o ON o.id=s.observation_id WHERE"
                            + " s.task_id=? ORDER BY s.observation_id,s.dimension LIMIT ? OFFSET ?"
                            + " FOR SHARE",
                        taskId,
                        size,
                        (page - 1) * size);
        var values = new ArrayList<SelectionViews.DifferenceSubjectRow>();
        for (var row : rows) {
            // decisions, links and repairLinks are read per subject in the legacy append order.
            var decisionRows =
                    db.queryForList(
                            "SELECT * FROM fams_inventory_review_decision WHERE observation_id=?"
                                    + " AND dimension=? ORDER BY after_version FOR SHARE",
                            row.get("observation_id"),
                            row.get("dimension"));
            var linkRows =
                    db.queryForList(
                            "SELECT * FROM fams_inventory_review_transfer WHERE observation_id=?"
                                    + " AND dimension=? ORDER BY decision_version FOR SHARE",
                            row.get("observation_id"),
                            row.get("dimension"));
            var repairRows =
                    db.queryForList(
                            "SELECT * FROM fams_inventory_review_repair WHERE observation_id=? AND"
                                    + " dimension=? ORDER BY decision_version FOR SHARE",
                            row.get("observation_id"),
                            row.get("dimension"));
            values.add(SelectionViews.differenceSubject(row, decisionRows, linkRows, repairRows));
        }
        LOG.debug("Difference page requested for inventory task {} page {} size {}.", taskId, page, size);
        return new SelectionViews.DifferencePage(
                values,
                page,
                size,
                Objects.requireNonNull(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM fams_inventory_review_subject WHERE task_id=?"
                                        + " FOR SHARE",
                                Long.class,
                                taskId),
                        TOTAL_REQUIRED));
    }

    @Transactional(
        isolation = Isolation.REPEATABLE_READ,
        rollbackFor = Exception.class,
        noRollbackFor = InventoryReviewConflict.class)
    public SelectionViews.DifferencePrepareReply prepare(
            Actor actor,
            long taskId,
            long version,
            UUID key,
            InventoryDifferenceInput.Prepare input) {
        var current = admin(actor);
        var task = task(taskId);
        String hash = hash(version, input);
        var prior =
                replay(
                        actor,
                        current,
                        task,
                        "PREPARE_DIFFERENCES",
                        key,
                        hash,
                        SelectionViews.DifferencePrepareReply.class);
        if (prior != null) {
            return prior;
        }
        reviewable(actor, current, task, version);
        if (input.observationIds().stream().distinct().count() != input.observationIds().size()) {
            throw new InventoryFailure(400, "INVENTORY_REVIEW_OBSERVATION_DUPLICATE");
        }
        int created = 0;
        for (long id : input.observationIds().stream().sorted().toList()) {
            var rows =
                    db.queryForList(
                            "SELECT * FROM fams_inventory_observation WHERE task_id=? AND id=? FOR"
                                    + " SHARE",
                            taskId,
                            id);
            if (rows.isEmpty()) {
                throw new InventoryFailure(404, "INVENTORY_OBSERVATION_NOT_FOUND");
            }
            var observation = rows.getFirst();
            if ("EXPIRED".equals(observation.get("outcome"))
                    || "DUPLICATE".equals(observation.get("outcome"))) {
                continue;
            }
            var dimensions = requiredDimensions(task, observation);
            for (String dimension : dimensions) {
                var present =
                        db.queryForList(
                                "SELECT version FROM fams_inventory_review_subject WHERE"
                                        + " observation_id=? AND dimension=? FOR UPDATE",
                                id,
                                dimension);
                if (present.isEmpty()) {
                    db.update(
                            "INSERT INTO"
                                + " fams_inventory_review_subject(observation_id,dimension,task_id,item_id,"
                                + "recheck_generation)"
                                + " VALUES (?,?,?,?,?)",
                            id,
                            dimension,
                            taskId,
                            observation.get("item_id"),
                            observation.get("recheck_generation"));
                    created++;
                }
            }
        }
        boolean changed = created > 0;
        LOG.info("Difference preparation committed for inventory task {} by actor {}.", taskId, actor.id());
        return finish(
                actor,
                current,
                task,
                version,
                key,
                "PREPARE_DIFFERENCES",
                hash,
                new SelectionViews.DifferencePrepareReply(
                        created, task.get("id").toString(), versionAfter(version, changed)),
                changed);
    }

    /**
     * Pure derivation used again at final acceptance, including evidence never explicitly listed.
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public java.util.Set<String> requiredDimensions(
            Map<String, Object> task, Map<String, Object> observation) {
        var itemId = (Number) observation.get("item_id");
        var publishedAt = task.get("published_at");
        return requiredDimensions(number(task, "id"), publishedAt == null ? null : instant(publishedAt),
                new DimensionEvidence(itemId == null ? null : itemId.longValue(),
                        number(observation, "recheck_generation"), observation.get("outcome").toString(),
                        observation.get("receipt_json").toString(), observation.get("facts_json").toString()));
    }

    record DimensionEvidence(Long itemId, long recheckGeneration, String outcome, String receiptJson,
            String factsJson) {}

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    java.util.Set<String> requiredDimensions(long taskId, Instant publishedAt, DimensionEvidence observation) {
        var dimensions = new LinkedHashSet<String>();
        var receipt = json.readTree(observation.receiptJson());
        for (var dimension : receipt.path("differences")) {
            dimensions.add(dimension.asText());
        }
        String special =
                switch (observation.outcome()) {
                    case "CONFLICT_REVIEW" -> "CONFLICT";
                    case "OLD_ASSIGNMENT_REVIEW" -> "OLD_ASSIGNMENT";
                    case "TIME_REVIEW" -> "TIME";
                    case "FINDING_REVIEW" -> "FINDING";
                    case "LATE_REVIEW" -> "LATE";
                    default -> null;
                };
        if (special != null) {
            dimensions.add(special);
        }
        if (observation.itemId() == null
                && "TIME_REVIEW".equals(observation.outcome())) {
            dimensions.add("FINDING");
        }
        if (observation.itemId() != null) {
            var item = tasks.sharedItem(taskId, observation.itemId());
            Long variants =
                    db.queryForObject(
                            "SELECT COUNT(DISTINCT fact_sha256) FROM fams_inventory_observation"
                                    + " WHERE task_id=? AND item_id=? AND recheck_generation=? AND"
                                    + " outcome NOT IN ('EXPIRED','DUPLICATE','LATE_REVIEW') FOR"
                                    + " SHARE",
                            Long.class,
                            taskId,
                            item.id(),
                            observation.recheckGeneration());
            if (variants != null && variants > 1) {
                dimensions.add("CONFLICT");
            }
            var book = json.readTree(item.snapshotJson());
            var actual = json.readTree(observation.factsJson()).path("actual");
            if (!Objects.equals(
                    scalar(book.path("locationId")), scalar(actual.path("locationId")))) {
                dimensions.add("LOCATION");
            }
            if (!Objects.equals(
                    scalar(book.path("custodyType")), scalar(actual.path("custodyType")))) {
                dimensions.add("USAGE_MODE");
            }
            var owner =
                    "SHARED".equals(scalar(book.path("custodyType")))
                            ? book.path("departmentResponsibleEmployeeId")
                            : book.path("responsibleEmployeeId");
            if (!Objects.equals(scalar(owner), scalar(actual.path("responsibleEmployeeId")))) {
                dimensions.add("RESPONSIBILITY");
            }
            if (!"GOOD".equals(scalar(actual.path("condition")))) {
                dimensions.add("CONDITION");
            }
            if (scalar(actual.path("unknownReason")) != null
                    && !actual.path("unknownReason").asText().isBlank()) {
                dimensions.add("UNKNOWN");
            }
            var context =
                    assets.contexts(
                                    List.of(item.assetId()),
                                    publishedAt)
                            .get(item.assetId());
            if (context == null || !context.movements().isEmpty()) {
                dimensions.add("PERIOD_MOVEMENT");
            }
            if (context != null) {
                var latest = json.readTree(context.snapshotJson());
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
                    if (!Objects.equals(scalar(book.path(field)), scalar(latest.path(field)))) {
                        dimensions.add("PERIOD_MOVEMENT");
                        break;
                    }
                }
            }
        }
        LOG.debug("Required difference dimensions resolved for a locked observation.");
        return java.util.Set.copyOf(dimensions);
    }

    @Transactional(
        isolation = Isolation.REPEATABLE_READ,
        rollbackFor = Exception.class,
        noRollbackFor = InventoryReviewConflict.class)
    public SelectionViews.DifferenceDecisionReply decide(
            Actor actor,
            long taskId,
            long version,
            UUID key,
            InventoryDifferenceInput.Decision input) {
        var current = admin(actor);
        var task = task(taskId);
        String hash = hash(version, input);
        var prior =
                replay(
                        actor,
                        current,
                        task,
                        "DECIDE_DIFFERENCES",
                        key,
                        hash,
                        SelectionViews.DifferenceDecisionReply.class);
        if (prior != null) {
            return prior;
        }
        if (List.of("FORMAL_REPAIR", "LINK_REPAIR", "REFRESH_REPAIR").contains(input.method())) {
            return decideRepair(actor, current, task, version, key, hash, input);
        }
        if (!List.of("BOOK_CORRECT", "CONTINUE_SEARCH", "FORMAL_TRANSFER", "REFRESH_TRANSFER")
                .contains(input.method())) {
            throw new InventoryFailure(400, "INVENTORY_REVIEW_METHOD_INVALID");
        }
        var rows = new ArrayList<Map<String, Object>>();
        var identities = new LinkedHashSet<String>();
        Long itemId = null;
        for (var ref : input.subjects()) {
            if (!identities.add(ref.observationId() + ":" + ref.dimension())) {
                throw new InventoryFailure(400, "INVENTORY_REVIEW_SUBJECT_DUPLICATE");
            }
            var found =
                    db.queryForList(
                            "SELECT * FROM fams_inventory_review_subject WHERE task_id=? AND"
                                    + " observation_id=? AND dimension=? FOR UPDATE",
                            taskId,
                            ref.observationId(),
                            ref.dimension());
            if (found.isEmpty()) {
                throw new InventoryFailure(404, "INVENTORY_REVIEW_SUBJECT_NOT_FOUND");
            }
            var subject = found.getFirst();
            if (number(subject, "version") != ref.version()
                    || List.of("CLOSED", "TRANSFERRED").contains(subject.get("subject_status"))) {
                reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", subject);
            }
            if (subject.get("item_id") == null) {
                throw new InventoryFailure(409, "INVENTORY_FINDING_BUSINESS_REQUIRED");
            }
            long owner = number(subject, "item_id");
            if (itemId != null && itemId != owner) {
                throw new InventoryFailure(400, "INVENTORY_REVIEW_JOINT_ASSET_REQUIRED");
            }
            itemId = owner;
            rows.add(subject);
        }
        reviewable(actor, current, task, version);
        var item =
                db.queryForMap(
                        "SELECT * FROM fams_inventory_item WHERE task_id=? AND id=? FOR UPDATE",
                        taskId,
                        itemId);
        if (!assets.matchesVersion(number(item, "asset_id"), input.assetVersion())) {
            reject(actor, current, task, "INVENTORY_REVIEW_ASSET_CHANGED", Map.of());
        }
        var links = new ArrayList<InventoryTransferPort.Link>();
        for (var row : rows) {
            if ("PROCESSING".equals(row.get("subject_status"))
                    && !db.queryForList(
                                    "SELECT repair_id FROM fams_inventory_review_repair WHERE"
                                            + " observation_id=? AND dimension=? LIMIT 1 FOR SHARE",
                                    row.get("observation_id"),
                                    row.get("dimension"))
                            .isEmpty()) {
                throw new InventoryFailure(409, "INVENTORY_REPAIR_PROGRESS_REQUIRED");
            }
            if ("PROCESSING".equals(row.get("subject_status"))
                    && !db.queryForList(
                                    "SELECT transfer_id FROM fams_inventory_review_transfer WHERE"
                                            + " observation_id=? AND dimension=? LIMIT 1 FOR SHARE",
                                    row.get("observation_id"),
                                    row.get("dimension"))
                            .isEmpty()
                    && !"REFRESH_TRANSFER".equals(input.method())) {
                throw new InventoryFailure(409, "INVENTORY_TRANSFER_PROGRESS_REQUIRED");
            }
            if ("REFRESH_TRANSFER".equals(input.method())) {
                var existing =
                        db.queryForList(
                                "SELECT transfer_id FROM fams_inventory_review_transfer WHERE"
                                    + " observation_id=? AND dimension=? ORDER BY decision_version"
                                    + " DESC LIMIT 1 FOR SHARE",
                                row.get("observation_id"),
                                row.get("dimension"));
                if (existing.isEmpty()) {
                    throw new InventoryFailure(409, "INVENTORY_TRANSFER_LINK_REQUIRED");
                }
                links.add(progress(actor, number(existing.getFirst(), "transfer_id")));
            } else if ("CONTINUE_SEARCH".equals(input.method())) {
                if (!List.of("UNKNOWN", "CONFLICT", "OLD_ASSIGNMENT", "TIME")
                        .contains(row.get("dimension"))) {
                    throw new InventoryFailure(400, "INVENTORY_SEARCH_DIMENSION_INVALID");
                }
            } else if (!List.of("LOCATION", "USAGE_MODE", "RESPONSIBILITY", "PERIOD_MOVEMENT")
                    .contains(row.get("dimension"))) {
                throw new InventoryFailure(409, "INVENTORY_SPECIAL_EVIDENCE_REQUIRED");
            }
        }
        InventoryTransferPort.Link created = null;
        if ("FORMAL_TRANSFER".equals(input.method())) {
            if (input.transferTarget() == null) {
                throw new InventoryFailure(400, "INVENTORY_TRANSFER_TARGET_REQUIRED");
            }
            try {
                created =
                        transfers.createAndSubmit(
                                actor,
                                "inventory:" + taskId + ":" + key,
                                number(item, "asset_id"),
                                input.assetVersion(),
                                input.transferTarget(),
                                input.reason());
            } catch (InventoryTransferPort.Failure failure) {
                throw new InventoryFailure(failure.status(), failure.getMessage());
            }
        }
        int index = 0;
        var decisions = new ArrayList<SelectionViews.DifferenceDecisionItem>();
        for (var row : rows) {
            var linked = created != null ? created : links.isEmpty() ? null : links.get(index);
            String status = "BOOK_CORRECT".equals(input.method()) ? "CLOSED" : "PROCESSING";
            if ("REFRESH_TRANSFER".equals(input.method())) {
                status =
                        "COMPLETED".equals(Objects.requireNonNull(linked).status())
                                ? "CLOSED"
                                : List.of("CANCELLED", "REJECTED").contains(linked.status())
                                        ? "OPEN"
                                        : "PROCESSING";
            }
            long before = number(row, "version"), after = before + 1;
            db.update(
                    "UPDATE fams_inventory_review_subject SET"
                        + " subject_status=?,method=?,reason=?,evidence=?,reviewer_account_id=?,reviewer_username=?,"
                        + "reviewed_at=?,version=?"
                        + " WHERE observation_id=? AND dimension=?",
                    status,
                    input.method(),
                    input.reason(),
                    input.evidence(),
                    current.id(),
                    current.username(),
                    now(),
                    after,
                    row.get("observation_id"),
                    row.get("dimension"));
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_review_decision(task_id,observation_id,dimension,before_version,"
                        + "after_version,method,subject_status,reason,evidence,reviewed_asset_version,actor_account_id,"
                        + "actor_username,occurred_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    taskId,
                    row.get("observation_id"),
                    row.get("dimension"),
                    before,
                    after,
                    input.method(),
                    status,
                    input.reason(),
                    input.evidence(),
                    input.assetVersion(),
                    current.id(),
                    current.username(),
                    now());
            if (created != null) {
                db.update(
                        "INSERT INTO"
                            + " fams_inventory_review_transfer(observation_id,dimension,decision_version,transfer_id,"
                            + "transfer_item_id,created_at)"
                            + " VALUES (?,?,?,?,?,?)",
                        row.get("observation_id"),
                        row.get("dimension"),
                        after,
                        Long.parseLong(created.requestId()),
                        Long.parseLong(created.itemId()),
                        now());
            }
            decisions.add(
                    new SelectionViews.DifferenceDecisionItem(
                            row.get("observation_id").toString(),
                            (String) row.get("dimension"),
                            after,
                            status,
                            linked == null ? "" : linked.requestId(),
                            null,
                            null));
            index++;
        }
        LOG.info("Difference decision committed for inventory task {} by actor {}.", taskId, actor.id());
        return finish(
                actor,
                current,
                task,
                version,
                key,
                "DECIDE_DIFFERENCES",
                hash,
                new SelectionViews.DifferenceDecisionReply(
                        decisions, task.get("id").toString(), versionAfter(version, true)),
                true);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SelectionViews.DifferenceRepairContext repairContext(
            Actor actor, long taskId, long observationId) {
        admin(actor);
        var task = task(taskId);
        var subject = repairSubject(taskId, observationId);
        var observation = repairObservation(taskId, observationId);
        var item =
                db.queryForMap(
                        "SELECT * FROM fams_inventory_item WHERE task_id=? AND id=? FOR SHARE",
                        taskId,
                        subject.get("item_id"));
        long asset = number(item, "asset_id");
        var context = assets.contexts(List.of(asset), java.time.Instant.EPOCH).get(asset);
        if (context == null) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_ASSET_CHANGED");
        }
        var repairLinks =
                db.queryForList(
                        "SELECT * FROM fams_inventory_review_repair WHERE observation_id=?"
                                + " AND dimension='CONDITION' ORDER BY decision_version FOR"
                                + " SHARE",
                        observationId);
        LOG.debug("Difference repair context requested for task {} observation {}.", taskId, observationId);
        return new SelectionViews.DifferenceRepairContext(
                Long.toString(taskId),
                number(task, "version"),
                Long.toString(observationId),
                number(subject, "version"),
                (String) subject.get("subject_status"),
                Long.toString(asset),
                json.readTree(context.snapshotJson()),
                SelectionViews.timeValue(observation.get("raw_observed_at")),
                json.readTree(observation.get("facts_json").toString()),
                SelectionViews.repairLinks(repairLinks));
    }

    private SelectionViews.DifferenceDecisionReply decideRepair(
            Actor actor,
            Current current,
            Map<String, Object> task,
            long version,
            UUID key,
            String hash,
            InventoryDifferenceInput.Decision input) {
        if (input.subjects().size() != 1
                || !"CONDITION".equals(input.subjects().getFirst().dimension())
                || input.transferTarget() != null) {
            throw new InventoryFailure(400, "INVENTORY_REPAIR_CONDITION_REQUIRED");
        }
        long taskId = number(task, "id");
        var ref = input.subjects().getFirst();
        var subject = repairSubject(taskId, ref.observationId());
        if (number(subject, "version") != ref.version()
                || List.of("CLOSED", "TRANSFERRED").contains(subject.get("subject_status"))) {
            reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", subject);
        }
        reviewable(actor, current, task, version);
        var observation = repairObservation(taskId, ref.observationId());
        var item =
                db.queryForMap(
                        "SELECT * FROM fams_inventory_item WHERE task_id=? AND id=? FOR UPDATE",
                        taskId,
                        subject.get("item_id"));
        long asset = number(item, "asset_id");
        if (!assets.matchesVersion(asset, input.assetVersion())) {
            reject(actor, current, task, "INVENTORY_REVIEW_ASSET_CHANGED", Map.of());
        }
        var existing =
                db.queryForList(
                        "SELECT repair_id FROM fams_inventory_review_repair WHERE observation_id=?"
                            + " AND dimension='CONDITION' ORDER BY decision_version DESC LIMIT 1"
                            + " FOR SHARE",
                        ref.observationId());
        boolean refresh = "REFRESH_REPAIR".equals(input.method());
        if ("PROCESSING".equals(subject.get("subject_status")) && !refresh) {
            throw new InventoryFailure(409, "INVENTORY_REPAIR_PROGRESS_REQUIRED");
        }
        InventoryRepairPort.Link linked;
        try {
            if (refresh) {
                if (existing.isEmpty()) {
                    throw new InventoryFailure(409, "INVENTORY_REPAIR_LINK_REQUIRED");
                }
                linked = repairs.progress(actor, number(existing.getFirst(), "repair_id"), asset);
            } else {
                var damage = input.repair();
                if (damage == null
                        || !damage.physicalDamageChecked()
                        || !damage.discoveryTimeVerified()
                        || damage.verifiedDiscoveryAt() == null
                        || damage.verifiedDiscoveryAt().isAfter(clock.instant())
                        || !damage.verifiedDiscoveryAt()
                                .equals(
                                        damage.verifiedDiscoveryAt()
                                                .truncatedTo(
                                                        java.time.temporal.ChronoUnit.MILLIS))) {
                    throw new InventoryFailure(400, "INVENTORY_REPAIR_VERIFICATION_REQUIRED");
                }
                var facts = json.readTree(observation.get("facts_json").toString());
                var photos = new ArrayList<UUID>();
                for (var photo : facts.path("photoIds")) {
                    photos.add(UUID.fromString(photo.asText()));
                }
                var evidence =
                        new InventoryRepairPort.Evidence(
                                "CONDITION",
                                Long.toString(taskId),
                                Long.toString(ref.observationId()),
                                observation.get("client_event_id").toString(),
                                photos,
                                wire(observation.get("raw_observed_at")).toString(),
                                observation.get("facts_json").toString(),
                                damage.verifiedDiscoveryAt(),
                                input.evidence());
                if ("FORMAL_REPAIR".equals(input.method())) {
                    if (damage.repairId() != null
                            || damage.fault() == null
                            || damage.fault().isBlank()
                            || damage.fault().length() < 3
                            || damage.fault().length() > 2000
                            || damage.impact() == null
                            || !List.of("LOW", "MEDIUM", "HIGH").contains(damage.impact())) {
                        throw new InventoryFailure(400, "INVENTORY_REPAIR_SUBMISSION_INVALID");
                    }
                    linked =
                            repairs.create(
                                    actor,
                                    key,
                                    asset,
                                    input.assetVersion(),
                                    damage.fault(),
                                    damage.impact(),
                                    evidence);
                } else {
                    if (damage.repairId() == null || damage.repairVersion() == null) {
                        throw new InventoryFailure(400, "INVENTORY_REPAIR_LINK_REQUIRED");
                    }
                    linked =
                            repairs.link(
                                    actor,
                                    damage.repairId(),
                                    asset,
                                    damage.repairVersion(),
                                    evidence);
                }
            }
        } catch (InventoryRepairPort.Failure failure) {
            throw new InventoryFailure(failure.status(), failure.getMessage());
        }
        String status =
                refresh && "COMPLETED".equals(linked.status())
                        ? "CLOSED"
                        : refresh && List.of("REJECTED", "CANCELLED").contains(linked.status())
                                ? "OPEN"
                                : "PROCESSING";
        long before = number(subject, "version"), after = before + 1;
        db.update(
                "UPDATE fams_inventory_review_subject SET"
                    + " subject_status=?,method=?,reason=?,evidence=?,reviewer_account_id=?,reviewer_username=?,"
                    + "reviewed_at=?,version=?"
                    + " WHERE observation_id=? AND dimension='CONDITION'",
                status,
                input.method(),
                input.reason(),
                input.evidence(),
                current.id(),
                current.username(),
                now(),
                after,
                ref.observationId());
        db.update(
                "INSERT INTO"
                    + " fams_inventory_review_decision(task_id,observation_id,dimension,before_version,after_version,"
                    + "method,subject_status,reason,evidence,reviewed_asset_version,actor_account_id,actor_username,"
                    + "occurred_at)"
                    + " VALUES (?,?,'CONDITION',?,?,?,?,?,?,?,?,?,?)",
                taskId,
                ref.observationId(),
                before,
                after,
                input.method(),
                status,
                input.reason(),
                input.evidence(),
                input.assetVersion(),
                current.id(),
                current.username(),
                now());
        if (!refresh) {
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_review_repair(observation_id,dimension,decision_version,repair_id,"
                        + "created_at)"
                        + " VALUES (?,'CONDITION',?,?,?)",
                    ref.observationId(),
                    after,
                    linked.repairId(),
                    now());
        }
        return finish(
                actor,
                current,
                task,
                version,
                key,
                "DECIDE_DIFFERENCES",
                hash,
                new SelectionViews.DifferenceDecisionReply(
                        List.of(
                                new SelectionViews.DifferenceDecisionItem(
                                        Long.toString(ref.observationId()),
                                        "CONDITION",
                                        after,
                                        status,
                                        "",
                                        linked.repairId(),
                                        linked.status())),
                        task.get("id").toString(),
                        versionAfter(version, true)),
                true);
    }

    private Map<String, Object> repairSubject(long taskId, long observationId) {
        var rows =
                db.queryForList(
                        "SELECT * FROM fams_inventory_review_subject WHERE task_id=? AND"
                                + " observation_id=? AND dimension='CONDITION' FOR UPDATE",
                        taskId,
                        observationId);
        if (rows.isEmpty() || rows.getFirst().get("item_id") == null) {
            throw new InventoryFailure(404, "INVENTORY_REPAIR_CONDITION_NOT_FOUND");
        }
        return rows.getFirst();
    }

    private Map<String, Object> repairObservation(long taskId, long observationId) {
        var rows =
                db.queryForList(
                        "SELECT * FROM fams_inventory_observation WHERE task_id=? AND id=? FOR"
                                + " SHARE",
                        taskId,
                        observationId);
        if (rows.isEmpty()
                || List.of("LATE_REVIEW", "EXPIRED", "DUPLICATE")
                        .contains(rows.getFirst().get("outcome"))
                || !"DAMAGED"
                        .equals(
                                json.readTree(rows.getFirst().get("facts_json").toString())
                                        .path("actual")
                                        .path("condition")
                                        .asText())) {
            throw new InventoryFailure(409, "INVENTORY_REPAIR_DAMAGE_REQUIRED");
        }
        return rows.getFirst();
    }

    private String scalar(tools.jackson.databind.JsonNode node) {
        return node.isNull() || node.isMissingNode() ? null : node.asText();
    }

    private InventoryTransferPort.Link progress(Actor actor, long id) {
        try {
            return transfers.progress(actor, id);
        } catch (InventoryTransferPort.Failure failure) {
            throw new InventoryFailure(failure.status(), failure.getMessage());
        }
    }

    private Current admin(Actor actor) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) {
            throw new InventoryFailure(403, "INVENTORY_REVIEW_ADMIN_REQUIRED");
        }
        return current;
    }

    private Map<String, Object> task(long id) {
        var rows = db.queryForList("SELECT * FROM fams_inventory_task WHERE id=? FOR UPDATE", id);
        if (rows.isEmpty()
                || List.of("DRAFT", "DELETED").contains(rows.getFirst().get("task_status"))) {
            throw new InventoryFailure(404, "INVENTORY_REVIEW_TASK_NOT_FOUND");
        }
        return rows.getFirst();
    }

    private void reviewable(Actor actor, Current current, Map<String, Object> task, long version) {
        if (number(task, "version") != version
                || !List.of("IN_PROGRESS", "WAITING_REVIEW").contains(task.get("task_status"))) {
            reject(actor, current, task, "INVENTORY_REVIEW_TASK_CHANGED", Map.of());
        }
    }

    private void reject(
            Actor actor,
            Current current,
            Map<String, Object> task,
            String code,
            Map<String, Object> subject) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("taskVersion", task.get("version").toString());
        fields.put(
                "readOnlyUrl",
                InventoryReviewLinks.task(actor, number(task, "id")) + "/differences");
        for (String name :
                List.of(
                        "reviewer_username",
                        "reviewed_at",
                        "method",
                        "subject_status",
                        "version")) {
            if (subject.get(name) != null) {
                fields.put(name, wire(subject.get(name)).toString());
            }
        }
        if (subject.get("reviewer_username") != null) {
            fields.put("processedBy", subject.get("reviewer_username").toString());
        }
        if (subject.get("reviewed_at") != null) {
            fields.put("processedAt", wire(subject.get("reviewed_at")).toString());
        }
        fields.put(
                "result",
                subject.getOrDefault("subject_status", task.get("task_status")).toString());
        audit(
                actor,
                current,
                task,
                "INVENTORY_DIFFERENCE_CONFLICT_REJECTED",
                Map.of("code", code, "fields", fields));
        throw new InventoryReviewConflict(code, fields);
    }

    /** Replays a stored receipt into the typed exit of its own operation (JAVA-16a blueprint). */
    private <T> T replay(
            Actor actor,
            Current current,
            Map<String, Object> task,
            String operation,
            UUID key,
            String hash,
            Class<T> type) {
        var rows =
                db.queryForList(
                        "SELECT payload_sha256,CAST(response_json AS CHAR) AS response FROM"
                                + " fams_inventory_review_receipt WHERE task_id=? AND"
                                + " actor_account_id=? AND operation=? AND request_id=? FOR UPDATE",
                        task.get("id"),
                        current.id(),
                        operation,
                        key.toString());
        if (rows.isEmpty()) {
            return null;
        }
        if (!hash.equals(rows.getFirst().get("payload_sha256"))) {
            reject(actor, current, task, "INVENTORY_REVIEW_IDEMPOTENCY_CONFLICT", Map.of());
        }
        return json.readValue(rows.getFirst().get("response").toString(), type);
    }

    /**
     * Persists the already assembled reply. The caller builds it in place of the legacy
     * LinkedHashMap merge (payload keys, then taskId/version), which reads no row, so the
     * UPDATE/audit/receipt order below is the frozen one.
     */
    private <T> T finish(
            Actor actor,
            Current current,
            Map<String, Object> task,
            long version,
            UUID key,
            String operation,
            String hash,
            T result,
            boolean changed) {
        long after = versionAfter(version, changed);
        if (changed) {
            db.update(
                    "UPDATE fams_inventory_task SET version=?,updated_at=? WHERE id=?",
                    after,
                    now(),
                    task.get("id"));
        }
        audit(actor, current, task, operation, result);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_review_receipt(task_id,actor_account_id,operation,request_id,payload_sha256,"
                    + "response_json,created_at)"
                    + " VALUES (?,?,?,?,?,?,?)",
                task.get("id"),
                current.id(),
                operation,
                key.toString(),
                hash,
                json.writeValueAsString(result),
                now());
        return result;
    }

    /** The frozen finish() version arithmetic: only a changing command bumps the task version. */
    private static long versionAfter(long version, boolean changed) {
        return version + (changed ? 1 : 0);
    }

    private void audit(
            Actor actor, Current current, Map<String, Object> task, String action, Object detail) {
        String body = json.writeValueAsString(detail);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_task_event(task_id,actor_account_id,action,detail_json,occurred_at)"
                    + " VALUES (?,?,?,?,?)",
                task.get("id"),
                current.id(),
                action,
                body,
                now());
        db.update(
                "INSERT INTO"
                    + " fams_audit_event(request_id,actor_account_id,actor_role,action,resource_type,resource_id,"
                    + "before_version,after_version,occurred_at,detail_json)"
                    + " VALUES (?,?,'ASSET_ADMIN',?,'INVENTORY_TASK',?,?,?,?,?)",
                actor.requestId().toString(),
                current.id(),
                action,
                task.get("id"),
                task.get("version"),
                db.queryForObject(
                        "SELECT version FROM fams_inventory_task WHERE id=?",
                        Long.class,
                        task.get("id")),
                now(),
                body);
    }

    private String hash(long version, Object input) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            (version
                                                            + "\n"
                                                            + json.writeValueAsString(
                                                                    canonical(
                                                                            json.readValue(
                                                                                    json
                                                                                            .writeValueAsString(
                                                                                                    input),
                                                                                    Object.class))))
                                                    .getBytes(
                                                            java.nio.charset.StandardCharsets
                                                                    .UTF_8)));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private Object canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            var sorted = new java.util.TreeMap<String, Object>();
            map.forEach((key, child) -> sorted.put(key.toString(), canonical(child)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(this::canonical).toList();
        }
        return value;
    }

    private Object wire(Object value) {
        if (value instanceof Map<?, ?> map) {
            var result = new LinkedHashMap<String, Object>();
            map.forEach(
                    (key, child) ->
                            result.put(
                                    key.toString(),
                                    child instanceof Number
                                                    && (key.toString().equals("id")
                                                            || key.toString().endsWith("_id"))
                                            ? child.toString()
                                            : wire(child)));
            return result;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(this::wire).toList();
        }
        if (value instanceof Timestamp time) {
            return time.toInstant().toString();
        }
        if (value instanceof java.time.LocalDateTime time) {
            return time.toInstant(java.time.ZoneOffset.UTC).toString();
        }
        return value;
    }

    private long number(Map<String, Object> row, String name) {
        return ((Number) row.get(name)).longValue();
    }

    private java.time.Instant instant(Object value) {
        return value instanceof Timestamp time
                ? time.toInstant()
                : ((java.time.LocalDateTime) value).toInstant(java.time.ZoneOffset.UTC);
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
    }
}
