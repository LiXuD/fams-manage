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
    private final InventorySelectionRepository selection;
    private final ObjectMapper json;
    private final RequisitionActorContext actors;
    private final AssetInventoryReviewPort assets;
    private final InventoryTransferPort transfers;
    private final InventoryRepairPort repairs;
    private final Clock clock;

    public InventoryDifferenceService(
            JdbcTemplate db,
            InventoryTaskRepository tasks,
            InventorySelectionRepository selection,
            ObjectMapper json,
            RequisitionActorContext actors,
            AssetInventoryReviewPort assets,
            InventoryTransferPort transfers,
            InventoryRepairPort repairs,
            Clock clock) {
        this.db = db;
        this.tasks = tasks;
        this.selection = selection;
        this.json = json;
        this.actors = actors;
        this.assets = assets;
        this.transfers = transfers;
        this.repairs = repairs;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SelectionViews.DifferencePage list(Actor actor, long taskId, int page, int size) {
        admin(actor);
        task(taskId);
        var rows = selection.differenceSubjects(taskId, size, (page - 1) * size);
        var values = new ArrayList<SelectionViews.DifferenceSubjectRow>();
        for (var row : rows) {
            long observationId = row.subject().observationId();
            String dimension = row.subject().dimension();
            var decisions = selection.decisions(observationId, dimension);
            var transfers = selection.transferLinks(observationId, dimension);
            var repairs = selection.repairLinks(observationId, dimension);
            values.add(SelectionViews.differenceSubject(row, decisions, transfers, repairs));
        }
        LOG.debug("Difference page requested for inventory task {} page {} size {}.", taskId, page, size);
        return new SelectionViews.DifferencePage(values, page, size, selection.differenceSubjectCount(taskId));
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
            var observation = selection.sharedObservation(taskId, id);
            if (observation == null) {
                throw new InventoryFailure(404, "INVENTORY_OBSERVATION_NOT_FOUND");
            }
            if ("EXPIRED".equals(observation.outcome()) || "DUPLICATE".equals(observation.outcome())) {
                continue;
            }
            var dimensions = requiredDimensions(taskId, task.publishedAt() == null ? null : instant(task.publishedAt()),
                    new DimensionEvidence(observation.itemId(), observation.recheckGeneration(),
                            observation.outcome(), observation.receiptJson(), observation.factsJson()));
            for (String dimension : dimensions) {
                if (!selection.hasLockedSubject(id, dimension)) {
                    db.update(
                            "INSERT INTO"
                                + " fams_inventory_review_subject(observation_id,dimension,task_id,item_id,"
                                + "recheck_generation)"
                                + " VALUES (?,?,?,?,?)",
                            id,
                            dimension,
                            taskId,
                            observation.itemId(),
                            observation.recheckGeneration());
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
                        created, Long.toString(task.id()), versionAfter(version, changed)),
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
        var rows = new ArrayList<InventorySelectionRepository.Subject>();
        var identities = new LinkedHashSet<String>();
        Long itemId = null;
        for (var ref : input.subjects()) {
            if (!identities.add(ref.observationId() + ":" + ref.dimension())) {
                throw new InventoryFailure(400, "INVENTORY_REVIEW_SUBJECT_DUPLICATE");
            }
            var subject = selection.lockedSubject(taskId, ref.observationId(), ref.dimension());
            if (subject == null) {
                throw new InventoryFailure(404, "INVENTORY_REVIEW_SUBJECT_NOT_FOUND");
            }
            if (subject.version() != ref.version()
                    || List.of("CLOSED", "TRANSFERRED").contains(subject.subjectStatus())) {
                reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", subject);
            }
            if (subject.itemId() == null) {
                throw new InventoryFailure(409, "INVENTORY_FINDING_BUSINESS_REQUIRED");
            }
            long owner = subject.itemId();
            if (itemId != null && itemId != owner) {
                throw new InventoryFailure(400, "INVENTORY_REVIEW_JOINT_ASSET_REQUIRED");
            }
            itemId = owner;
            rows.add(subject);
        }
        reviewable(actor, current, task, version);
        long asset = selection.lockedAssetId(taskId, itemId);
        if (!assets.matchesVersion(asset, input.assetVersion())) {
            reject(actor, current, task, "INVENTORY_REVIEW_ASSET_CHANGED", null);
        }
        var links = new ArrayList<InventoryTransferPort.Link>();
        for (var row : rows) {
            if ("PROCESSING".equals(row.subjectStatus())
                    && selection.hasSharedRepairLink(row.observationId(), row.dimension())) {
                throw new InventoryFailure(409, "INVENTORY_REPAIR_PROGRESS_REQUIRED");
            }
            if ("PROCESSING".equals(row.subjectStatus())
                    && selection.hasSharedTransferLink(row.observationId(), row.dimension())
                    && !"REFRESH_TRANSFER".equals(input.method())) {
                throw new InventoryFailure(409, "INVENTORY_TRANSFER_PROGRESS_REQUIRED");
            }
            if ("REFRESH_TRANSFER".equals(input.method())) {
                var transferId = selection.latestTransferId(row.observationId(), row.dimension());
                if (transferId == null) {
                    throw new InventoryFailure(409, "INVENTORY_TRANSFER_LINK_REQUIRED");
                }
                links.add(progress(actor, transferId));
            } else if ("CONTINUE_SEARCH".equals(input.method())) {
                if (!List.of("UNKNOWN", "CONFLICT", "OLD_ASSIGNMENT", "TIME")
                        .contains(row.dimension())) {
                    throw new InventoryFailure(400, "INVENTORY_SEARCH_DIMENSION_INVALID");
                }
            } else if (!List.of("LOCATION", "USAGE_MODE", "RESPONSIBILITY", "PERIOD_MOVEMENT")
                    .contains(row.dimension())) {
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
                                asset,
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
            long before = row.version(), after = before + 1;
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
                    row.observationId(),
                    row.dimension());
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_review_decision(task_id,observation_id,dimension,before_version,"
                        + "after_version,method,subject_status,reason,evidence,reviewed_asset_version,actor_account_id,"
                        + "actor_username,occurred_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    taskId,
                    row.observationId(),
                    row.dimension(),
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
                        row.observationId(),
                        row.dimension(),
                        after,
                        Long.parseLong(created.requestId()),
                        Long.parseLong(created.itemId()),
                        now());
            }
            decisions.add(
                    new SelectionViews.DifferenceDecisionItem(
                            Long.toString(row.observationId()),
                            row.dimension(),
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
                        decisions, Long.toString(task.id()), versionAfter(version, true)),
                true);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SelectionViews.DifferenceRepairContext repairContext(
            Actor actor, long taskId, long observationId) {
        admin(actor);
        var task = task(taskId);
        var subject = repairSubject(taskId, observationId);
        var observation = repairObservation(taskId, observationId);
        long asset = tasks.sharedItem(taskId, subject.itemId()).assetId();
        var context = assets.contexts(List.of(asset), java.time.Instant.EPOCH).get(asset);
        if (context == null) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_ASSET_CHANGED");
        }
        var repairLinks = selection.repairLinks(observationId, "CONDITION");
        LOG.debug("Difference repair context requested for task {} observation {}.", taskId, observationId);
        return new SelectionViews.DifferenceRepairContext(
                Long.toString(taskId),
                task.version(),
                Long.toString(observationId),
                subject.version(),
                subject.subjectStatus(),
                Long.toString(asset),
                json.readTree(context.snapshotJson()),
                SelectionViews.timeValue(observation.rawObservedAt()),
                json.readTree(observation.factsJson()),
                repairLinks.stream().map(SelectionViews::repairLink).toList());
    }

    private SelectionViews.DifferenceDecisionReply decideRepair(
            Actor actor,
            Current current,
            InventoryTaskRepository.Task task,
            long version,
            UUID key,
            String hash,
            InventoryDifferenceInput.Decision input) {
        if (input.subjects().size() != 1
                || !"CONDITION".equals(input.subjects().getFirst().dimension())
                || input.transferTarget() != null) {
            throw new InventoryFailure(400, "INVENTORY_REPAIR_CONDITION_REQUIRED");
        }
        long taskId = task.id();
        var ref = input.subjects().getFirst();
        var subject = repairSubject(taskId, ref.observationId());
        if (subject.version() != ref.version()
                || List.of("CLOSED", "TRANSFERRED").contains(subject.subjectStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", subject);
        }
        reviewable(actor, current, task, version);
        var observation = repairObservation(taskId, ref.observationId());
        long asset = selection.lockedAssetId(taskId, subject.itemId());
        if (!assets.matchesVersion(asset, input.assetVersion())) {
            reject(actor, current, task, "INVENTORY_REVIEW_ASSET_CHANGED", null);
        }
        var existing = selection.latestConditionRepairId(ref.observationId());
        boolean refresh = "REFRESH_REPAIR".equals(input.method());
        if ("PROCESSING".equals(subject.subjectStatus()) && !refresh) {
            throw new InventoryFailure(409, "INVENTORY_REPAIR_PROGRESS_REQUIRED");
        }
        InventoryRepairPort.Link linked;
        try {
            if (refresh) {
                if (existing == null) {
                    throw new InventoryFailure(409, "INVENTORY_REPAIR_LINK_REQUIRED");
                }
                linked = repairs.progress(actor, existing, asset);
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
                var facts = json.readTree(observation.factsJson());
                var photos = new ArrayList<UUID>();
                for (var photo : facts.path("photoIds")) {
                    photos.add(UUID.fromString(photo.asText()));
                }
                var evidence =
                        new InventoryRepairPort.Evidence(
                                "CONDITION",
                                Long.toString(taskId),
                                Long.toString(ref.observationId()),
                                observation.clientEventId(),
                                photos,
                                SelectionViews.timeValue(observation.rawObservedAt()),
                                observation.factsJson(),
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
        long before = subject.version(), after = before + 1;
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
                        Long.toString(task.id()),
                        versionAfter(version, true)),
                true);
    }

    private InventorySelectionRepository.Subject repairSubject(long taskId, long observationId) {
        var subject = selection.lockedSubject(taskId, observationId, "CONDITION");
        if (subject == null || subject.itemId() == null) {
            throw new InventoryFailure(404, "INVENTORY_REPAIR_CONDITION_NOT_FOUND");
        }
        return subject;
    }

    private InventorySelectionRepository.RepairObservation repairObservation(long taskId, long observationId) {
        var observation = selection.repairObservation(taskId, observationId);
        if (observation == null
                || List.of("LATE_REVIEW", "EXPIRED", "DUPLICATE").contains(observation.outcome())
                || !"DAMAGED".equals(json.readTree(observation.factsJson()).path("actual").path("condition").asText())) {
            throw new InventoryFailure(409, "INVENTORY_REPAIR_DAMAGE_REQUIRED");
        }
        return observation;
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

    private InventoryTaskRepository.Task task(long id) {
        var task = tasks.findTask(id, true);
        if (task == null || List.of("DRAFT", "DELETED").contains(task.taskStatus())) {
            throw new InventoryFailure(404, "INVENTORY_REVIEW_TASK_NOT_FOUND");
        }
        return task;
    }

    private void reviewable(Actor actor, Current current, InventoryTaskRepository.Task task, long version) {
        if (task.version() != version || !List.of("IN_PROGRESS", "WAITING_REVIEW").contains(task.taskStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_TASK_CHANGED", null);
        }
    }

    private void reject(
            Actor actor,
            Current current,
            InventoryTaskRepository.Task task,
            String code,
            InventorySelectionRepository.Subject subject) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("taskVersion", Long.toString(task.version()));
        fields.put("readOnlyUrl", InventoryReviewLinks.task(actor, task.id()) + "/differences");
        if (subject != null) {
            if (subject.reviewerUsername() != null) {
                fields.put("reviewer_username", subject.reviewerUsername());
            }
            String reviewedAt = SelectionViews.timeValue(subject.reviewedAt());
            if (reviewedAt != null) {
                fields.put("reviewed_at", reviewedAt);
            }
            if (subject.method() != null) {
                fields.put("method", subject.method());
            }
            fields.put("subject_status", subject.subjectStatus());
            fields.put("version", Long.toString(subject.version()));
            if (subject.reviewerUsername() != null) {
                fields.put("processedBy", subject.reviewerUsername());
            }
            if (reviewedAt != null) {
                fields.put("processedAt", reviewedAt);
            }
        }
        fields.put("result", subject == null ? task.taskStatus() : subject.subjectStatus());
        audit(actor, current, task, "INVENTORY_DIFFERENCE_CONFLICT_REJECTED", Map.of("code", code, "fields", fields));
        throw new InventoryReviewConflict(code, fields);
    }

    /** Replays a stored receipt into the typed exit of its own operation (JAVA-16a blueprint). */
    private <T> T replay(
            Actor actor,
            Current current,
            InventoryTaskRepository.Task task,
            String operation,
            UUID key,
            String hash,
            Class<T> type) {
        var receipt = selection.receipt(task.id(), current.id(), operation, key);
        if (receipt == null) {
            return null;
        }
        if (!hash.equals(receipt.payloadSha256())) {
            reject(actor, current, task, "INVENTORY_REVIEW_IDEMPOTENCY_CONFLICT", null);
        }
        return json.readValue(receipt.responseJson(), type);
    }

    /**
     * Persists the already assembled reply. The caller builds it in place of the legacy
     * LinkedHashMap merge (payload keys, then taskId/version), which reads no row, so the
     * UPDATE/audit/receipt order below is the frozen one.
     */
    private <T> T finish(
            Actor actor,
            Current current,
            InventoryTaskRepository.Task task,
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
                    task.id());
        }
        audit(actor, current, task, operation, result);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_review_receipt(task_id,actor_account_id,operation,request_id,payload_sha256,"
                    + "response_json,created_at)"
                    + " VALUES (?,?,?,?,?,?,?)",
                task.id(),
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
            Actor actor, Current current, InventoryTaskRepository.Task task, String action, Object detail) {
        String body = json.writeValueAsString(detail);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_task_event(task_id,actor_account_id,action,detail_json,occurred_at)"
                    + " VALUES (?,?,?,?,?)",
                task.id(),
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
                task.id(),
                task.version(),
                db.queryForObject(
                        "SELECT version FROM fams_inventory_task WHERE id=?",
                        Long.class,
                        task.id()),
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
