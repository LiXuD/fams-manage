package com.fams.inventory;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.inventory.InventoryDifferenceService.DimensionEvidence;
import com.fams.inventory.InventorySelectionRepository.Disposition;
import com.fams.inventory.InventorySelectionRepository.Event;
import com.fams.inventory.InventorySelectionRepository.Observation;
import com.fams.inventory.InventorySelectionRepository.Review;
import com.fams.inventory.InventorySelectionRepository.Subject;
import com.fams.inventory.InventoryTaskRepository.Item;
import com.fams.inventory.InventoryTaskRepository.Task;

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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Explicit, versioned evidence choices preserve every original collection fact and decision. */
@Service
@Profile("fams-product")
public class InventorySelectionService {
    private static final Logger LOG = LoggerFactory.getLogger(InventorySelectionService.class);
    private final JdbcTemplate db;
    private final InventoryReviewAudit reviewAudit;
    private final InventoryTaskRepository tasks;
    private final InventorySelectionRepository selections;
    private final ObjectMapper json;
    private final RequisitionActorContext actors;
    private final AssetInventoryReviewPort assets;
    private final Clock clock;
    private final InventoryDifferenceService differences;

    public InventorySelectionService(
            JdbcTemplate db,
            InventoryTaskRepository tasks,
            InventorySelectionRepository selections,
            ObjectMapper json,
            RequisitionActorContext actors,
            AssetInventoryReviewPort assets,
            Clock clock,
            InventoryDifferenceService differences) {
        this.db = db;
        this.tasks = tasks;
        this.selections = selections;
        this.json = json;
        this.actors = actors;
        this.assets = assets;
        this.clock = clock;
        this.reviewAudit = new InventoryReviewAudit(db, json, clock);
        this.differences = differences;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SelectionViews.SelectionDetailView detail(
            Actor actor, long taskId, long itemId, int page, int size) {
        InventoryReviewAccess.requireAdmin(actors, actor);
        var task = InventoryReviewAccess.lockTask(tasks, taskId);
        var item = item(taskId, itemId);
        var context = context(task, item);
        var rows = selections.events(taskId, itemId, size, ((long) page - 1) * size);
        var currentReview = review(item);
        // The COUNT FOR SHARE stays the last locked read of this exit (legacy argument order).
        long total = selections.eventCount(taskId, itemId);
        LOG.debug("Selection detail requested for task {} item {} page {} size {}.", taskId, itemId, page, size);
        return new SelectionViews.SelectionDetailView(
                Long.toString(taskId),
                task.version(),
                Long.toString(itemId),
                item.recheckGeneration(),
                SelectionViews.reviewChip(currentReview),
                digest(context),
                context.movements(),
                rows.stream().map(row -> SelectionViews.selectionEvent(json, row)).toList(),
                page,
                size,
                total);
    }

    @Transactional(
        isolation = Isolation.REPEATABLE_READ,
        rollbackFor = Exception.class,
        noRollbackFor = InventoryReviewConflict.class)
    public SelectionViews.SelectionReply select(
            Actor actor,
            long taskId,
            long itemId,
            long version,
            UUID key,
            InventorySelectionInput input) {
        var current = InventoryReviewAccess.requireAdmin(actors, actor);
        var task = InventoryReviewAccess.lockTask(tasks, taskId);
        String hash = hash(version + "\n" + itemId + "\n" + json.writeValueAsString(input));
        var previous = original(
                actor, current, task, key, "SELECT_EVIDENCE", hash, SelectionViews.SelectionReply.class);
        if (previous != null) {
            return previous;
        }
        var item = item(taskId, itemId);
        var prior = review(item);
        long reviewVersion = prior == null ? 0 : prior.version();
        if (item.recheckGeneration() != input.recheckGeneration()
                || reviewVersion != input.reviewVersion()
                || (prior != null && !"SELECTED".equals(prior.reviewStatus()))) {
            reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", prior);
        }
        if (task.version() != version
                || !List.of("IN_PROGRESS", "WAITING_REVIEW").contains(task.taskStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_TASK_CHANGED", prior);
        }
        if (!assets.matchesVersion(item.assetId(), input.assetVersion())) {
            reject(actor, current, task, "INVENTORY_REVIEW_ASSET_CHANGED", prior);
        }
        var context = context(task, item);
        if (!digest(context).equals(input.contextDigest())) {
            reject(actor, current, task, "INVENTORY_REVIEW_CONTEXT_CHANGED", prior);
        }
        var observation = observation(taskId, itemId, input.observationId(), input.recheckGeneration());
        var timeChoice = verifiedSelectionTime(observation, input, task);
        if (selections.roundHasDecisions(taskId, itemId, input.recheckGeneration())) {
            reject(actor, current, task, "INVENTORY_REVIEW_RECHECK_REQUIRED", prior);
        }
        long after = reviewVersion + 1;
        saveSelection(prior, input, timeChoice.selectedTime(), current, after, item);
        insertSelectionEvent(itemId, input, after, taskId, context, current, timeChoice);
        db.update(
                "UPDATE fams_inventory_task SET version=version+1,updated_at=? WHERE id=?",
                now(),
                taskId);
        var response =
                new SelectionViews.SelectionReply(
                        Long.toString(taskId),
                        Long.toString(itemId),
                        version + 1,
                        SelectionViews.reviewState(review(item)),
                        digest(context));
        reviewAudit.review(actor, current, task, "INVENTORY_EVIDENCE_SELECTED", response);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_review_receipt(task_id,actor_account_id,operation,request_id,payload_sha256,"
                    + "response_json,created_at)"
                    + " VALUES (?,?,'SELECT_EVIDENCE',?,?,?,?)",
                taskId,
                current.id(),
                key.toString(),
                hash,
                json.writeValueAsString(response),
                now());
        LOG.info("Inventory selection committed for task {} item {} by actor {}.", taskId, itemId, actor.id());
        return response;
    }

    private record SelectionTime(Instant selectedTime, boolean verified) { }

    private SelectionTime verifiedSelectionTime(InventorySelectionRepository.Observation observation,
            InventorySelectionInput input, InventoryTaskRepository.Task task) {
        String outcome = observation.outcome();
        boolean verified = "TIME_REVIEW".equals(outcome);
        Instant selectedTime;
        if (verified) {
            selectedTime = input.verifiedObservedAt();
        } else {
            if (input.verifiedObservedAt() != null) {
                throw new InventoryFailure(400, "INVENTORY_SELECTION_RETIME_FORBIDDEN");
            }
            selectedTime =
                    observation.calibratedObservedAt() == null
                            ? null
                            : instant(observation.calibratedObservedAt());
        }
        if (selectedTime == null
                || !selectedTime.equals(selectedTime.truncatedTo(ChronoUnit.MILLIS))
                || selectedTime.isBefore(instant(task.publishedAt()))
                || selectedTime.isAfter(instant(observation.receivedAt()))
                || selectedTime.isAfter(clock.instant())) {
            throw new InventoryFailure(400, "INVENTORY_SELECTION_TIME_INVALID");
        }
        return new SelectionTime(selectedTime, verified);
    }

    private void saveSelection(InventorySelectionRepository.Review prior, InventorySelectionInput input,
            Instant selectedTime, RequisitionActorContext.Current current, long after, Item item) {
        if (prior == null) {
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_item_review(item_id,recheck_generation,task_id,observation_id,"
                        + "review_status,verified_observed_at,reviewed_asset_version,reason,evidence,"
                        + "reviewer_account_id,reviewer_username,reviewed_at,version)"
                        + " VALUES (?,?,?,?,'SELECTED',?,?,?,?,?,?,?,?)",
                    item.id(),
                    input.recheckGeneration(),
                    item.taskId(),
                    input.observationId(),
                    Timestamp.from(selectedTime),
                    input.assetVersion(),
                    input.reason(),
                    input.evidence(),
                    current.id(),
                    current.username(),
                    now(),
                    after);
        } else {
            db.update(
                    "UPDATE fams_inventory_item_review SET observation_id=?,verified_observed_at=?,"
                        + "reviewed_asset_version=?,reason=?,evidence=?,reviewer_account_id=?,reviewer_username=?,"
                        + "reviewed_at=?,version=?"
                        + " WHERE item_id=? AND recheck_generation=? AND version=?",
                    input.observationId(),
                    Timestamp.from(selectedTime),
                    input.assetVersion(),
                    input.reason(),
                    input.evidence(),
                    current.id(),
                    current.username(),
                    now(),
                    after,
                    item.id(),
                    input.recheckGeneration(),
                    input.reviewVersion());
        }
    }

    private void insertSelectionEvent(long itemId, InventorySelectionInput input, long after, long taskId,
            AssetInventoryReviewPort.Context context, RequisitionActorContext.Current current,
            SelectionTime timeChoice) {
        db.update(
                "INSERT INTO"
                    + " fams_inventory_selection_event(item_id,recheck_generation,review_version,task_id,"
                    + "observation_id,review_status,verified_observed_at,time_source,reviewed_asset_version,"
                    + "physical_snapshot_json,movement_digest,movement_count,reason,evidence,actor_account_id,"
                    + "actor_username,recorded_at)"
                    + " VALUES (?,?,?,?,?,'SELECTED',?,?,?,?,?,?,?,?,?,?,?)",
                itemId,
                input.recheckGeneration(),
                after,
                taskId,
                input.observationId(),
                Timestamp.from(timeChoice.selectedTime()),
                timeChoice.verified() ? "ADMIN_VERIFIED" : "CALIBRATED",
                input.assetVersion(),
                json.writeValueAsString(physical(context)),
                digest(context),
                context.movements().size(),
                input.reason(),
                input.evidence(),
                current.id(),
                current.username(),
                now());
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SelectionViews.EvidenceSubjectView evidenceSubjects(
            Actor actor, long taskId, long itemId, long observationId) {
        InventoryReviewAccess.requireAdmin(actors, actor);
        var task = InventoryReviewAccess.lockTask(tasks, taskId);
        var item = item(taskId, itemId);
        var raw = observation(taskId, itemId, observationId, item.recheckGeneration());
        var rows = selections.subjects(observationId, false);
        var result = new java.util.ArrayList<SelectionViews.EvidenceSubjectRow>();
        for (var row : rows) {
            var decisions = selections.decisions(observationId, row.dimension());
            var links = selections.transferLinks(observationId, row.dimension());
            var repairs = selections.repairLinks(observationId, row.dimension());
            result.add(SelectionViews.evidenceSubject(row, decisions, links, repairs));
        }
        LOG.debug("Evidence subjects requested for task {} item {} observation {}.", taskId, itemId, observationId);
        return new SelectionViews.EvidenceSubjectView(
                result,
                requiredDimensions(task, raw).stream().sorted().toList());
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SelectionViews.DispositionPage dispositions(
            Actor actor, long taskId, long itemId, int page, int size) {
        InventoryReviewAccess.requireAdmin(actors, actor);
        InventoryReviewAccess.lockTask(tasks, taskId);
        item(taskId, itemId);
        var rows = selections.dispositions(taskId, itemId, size, ((long) page - 1) * size);
        long total = selections.dispositionCount(taskId, itemId);
        LOG.debug("Dispositions requested for task {} item {} page {} size {}.", taskId, itemId, page, size);
        return new SelectionViews.DispositionPage(
                rows.stream().map(SelectionViews::evidenceDisposition).toList(), total, page, size);
    }

    @Transactional(
        isolation = Isolation.REPEATABLE_READ,
        rollbackFor = Exception.class,
        noRollbackFor = InventoryReviewConflict.class)
    public SelectionViews.EvidenceDecisionReply decideEvidence(
            Actor actor,
            long taskId,
            long itemId,
            long version,
            UUID key,
            InventoryEvidenceInput.Decision input) {
        var current = InventoryReviewAccess.requireAdmin(actors, actor);
        var task = InventoryReviewAccess.lockTask(tasks, taskId);
        String fingerprint = hash(version + "\n" + itemId + "\n" + json.writeValueAsString(input));
        var original =
                original(
                        actor,
                        current,
                        task,
                        key,
                        "DECIDE_EVIDENCE",
                        fingerprint,
                        SelectionViews.EvidenceDecisionReply.class);
        if (original != null) {
            return original;
        }
        var item = item(taskId, itemId);
        var review = review(item);
        guardReview(
                actor,
                current,
                task,
                item,
                review,
                input.recheckGeneration(),
                input.reviewVersion());
        if (!List.of("VERIFY_SELECTED", "REJECT_EVIDENCE", "SUPPLEMENTAL")
                .contains(input.method())) {
            throw new InventoryFailure(400, "INVENTORY_REVIEW_METHOD_INVALID");
        }
        var observation =
                observation(taskId, itemId, input.observationId(), input.recheckGeneration());
        boolean chosen = review.observationId() == input.observationId();
        if (chosen != "VERIFY_SELECTED".equals(input.method())
                || chosen && !"SELECTED".equals(review.reviewStatus())) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_COUNTEREVIDENCE_REQUIRED");
        }
        if (!chosen) {
            var prior = selections.lockedDisposition(input.observationId());
            if (prior != null) {
                rejectSubject(actor, current, task, prior, "INVENTORY_REVIEW_EVIDENCE_ALREADY_DECIDED");
            }
        }
        var involved = checkedSubjects(actor, current, task, observation, input, chosen);
        guard(actor, current, task, item, review, version, input.recheckGeneration(),
                input.reviewVersion(), input.assetVersion(), input.contextDigest());
        verifyEvidenceLinks(item, review, observation, input, chosen);
        int closed = closeSubjects(current, taskId, involved, input, chosen);
        if (!chosen) {
            recordDisposition(current, item, review, input);
        }
        LOG.info("Evidence decision committed for task {} item {} by actor {}.", taskId, itemId, actor.id());
        return finishEvidence(
                actor,
                current,
                task,
                key,
                "DECIDE_EVIDENCE",
                fingerprint,
                new SelectionViews.EvidenceDecisionReply(
                        Long.toString(input.observationId()),
                        input.method(),
                        closed,
                        Long.toString(task.id()),
                        Long.toString(itemId),
                        version + 1));
    }

    private List<Subject> checkedSubjects(Actor actor, Current current, Task task, Observation observation,
            InventoryEvidenceInput.Decision input, boolean chosen) {
        var subjects = selections.subjects(input.observationId(), true);
        var provided = new java.util.TreeMap<String, Long>();
        for (var reference : input.subjects()) {
            if (provided.put(reference.dimension(), reference.version()) != null) {
                throw new InventoryFailure(400, "INVENTORY_REVIEW_SUBJECT_DUPLICATE");
            }
        }
        var required = requiredDimensions(task, observation);
        if (!subjects.stream()
                .map(row -> row.dimension())
                .collect(java.util.stream.Collectors.toSet())
                .containsAll(required)) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_PREPARATION_REQUIRED");
        }
        var involved =
                chosen
                        ? subjects.stream()
                                .filter(row -> special(row.dimension()))
                                .toList()
                        : subjects;
        if (provided.size() != involved.size()
                || involved.stream()
                        .anyMatch(row -> !provided.containsKey(row.dimension()))) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_ALL_DIMENSIONS_REQUIRED");
        }
        for (var subject : involved) {
            if (subject.version() != provided.get(subject.dimension())) {
                rejectSubject(actor, current, task, subject, "INVENTORY_REVIEW_VERSION_CONFLICT");
            }
        }
        if (chosen && involved.isEmpty()) {
            throw new InventoryFailure(400, "INVENTORY_REVIEW_NO_SPECIAL_DIMENSIONS");
        }
        if (chosen
                && involved.stream()
                        .allMatch(
                                row ->
                                        List.of("CLOSED", "TRANSFERRED")
                                                .contains(row.subjectStatus()))) {
            var winner =
                    involved.stream()
                            .filter(row -> row.reviewedAt() != null)
                            .max(
                                    java.util.Comparator.comparing(
                                            row -> instant(row.reviewedAt())))
                            .orElse(involved.getFirst());
            rejectSubject(
                    actor, current, task, winner, "INVENTORY_REVIEW_EVIDENCE_ALREADY_DECIDED");
        }
        return involved;
    }

    private void verifyEvidenceLinks(Item item, Review review, Observation observation,
            InventoryEvidenceInput.Decision input, boolean chosen) {
        if (chosen) {
            var event = selectionEvent(item, review);
            if (!input.contextDigest().equals(event.movementDigest())) {
                throw new InventoryFailure(409, "INVENTORY_REVIEW_CONTEXT_CHANGED");
            }
            retention(observation, instant(review.verifiedObservedAt()));
        }
        if ("REJECT_EVIDENCE".equals(input.method()) && selections.hasLinks(input.observationId())) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_LINKED_EVIDENCE_REQUIRED");
        }
    }

    private int closeSubjects(Current current, long taskId, List<Subject> involved,
            InventoryEvidenceInput.Decision input, boolean chosen) {
        int closed = 0;
        for (var subject : involved) {
            String dimension = subject.dimension();
            boolean close =
                    chosen || "REJECT_EVIDENCE".equals(input.method()) || special(dimension);
            if (!close
                    || List.of("CLOSED", "TRANSFERRED").contains(subject.subjectStatus())) {
                continue;
            }
            boolean linked = selections.hasLinks(input.observationId(), dimension);
            if ("PROCESSING".equals(subject.subjectStatus()) && linked) {
                throw new InventoryFailure(409, "INVENTORY_REVIEW_LINKED_EVIDENCE_REQUIRED");
            }
            long before = subject.version();
            db.update(
                    "UPDATE fams_inventory_review_subject SET"
                        + " subject_status='CLOSED',method=?,reason=?,evidence=?,reviewer_account_id=?,"
                        + "reviewer_username=?,reviewed_at=?,version=version+1"
                        + " WHERE observation_id=? AND dimension=? AND version=?",
                    input.method(),
                    input.reason(),
                    input.evidence(),
                    current.id(),
                    current.username(),
                    now(),
                    input.observationId(),
                    dimension,
                    before);
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_review_decision(task_id,observation_id,dimension,before_version,"
                        + "after_version,method,subject_status,reason,evidence,reviewed_asset_version,actor_account_id,"
                        + "actor_username,occurred_at)"
                        + " VALUES (?,?,?,?,?,?,'CLOSED',?,?,?,?,?,?)",
                    taskId,
                    input.observationId(),
                    dimension,
                    before,
                    before + 1,
                    input.method(),
                    input.reason(),
                    input.evidence(),
                    input.assetVersion(),
                    current.id(),
                    current.username(),
                    now());
            closed++;
        }
        return closed;
    }

    private void recordDisposition(Current current, Item item, Review review, InventoryEvidenceInput.Decision input) {
        db.update(
                "INSERT INTO"
                    + " fams_inventory_evidence_disposition(observation_id,task_id,item_id,recheck_generation,"
                    + "counter_observation_id,counter_review_version,disposition,reviewed_asset_version,"
                    + "context_digest,reason,evidence,actor_account_id,actor_username,recorded_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                input.observationId(),
                item.taskId(),
                item.id(),
                input.recheckGeneration(),
                review.observationId(),
                input.reviewVersion(),
                "REJECT_EVIDENCE".equals(input.method()) ? "REJECTED" : "SUPPLEMENTAL",
                input.assetVersion(),
                input.contextDigest(),
                input.reason(),
                input.evidence(),
                current.id(),
                current.username(),
                now());
    }

    @Transactional(
        isolation = Isolation.REPEATABLE_READ,
        rollbackFor = Exception.class,
        noRollbackFor = InventoryReviewConflict.class)
    public SelectionViews.EvidenceAcceptanceReply acceptSelected(
            Actor actor,
            long taskId,
            long itemId,
            long version,
            UUID key,
            InventoryEvidenceInput.Acceptance input) {
        var current = InventoryReviewAccess.requireAdmin(actors, actor);
        var task = InventoryReviewAccess.lockTask(tasks, taskId);
        String fingerprint = hash(version + "\n" + itemId + "\n" + json.writeValueAsString(input));
        var original =
                original(
                        actor,
                        current,
                        task,
                        key,
                        "ACCEPT_SELECTED",
                        fingerprint,
                        SelectionViews.EvidenceAcceptanceReply.class);
        if (original != null) {
            return original;
        }
        var item = item(taskId, itemId);
        var review = review(item);
        guard(
                actor,
                current,
                task,
                item,
                review,
                version,
                input.recheckGeneration(),
                input.reviewVersion(),
                input.assetVersion(),
                input.contextDigest());
        if (!"SELECTED".equals(review.reviewStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", review);
        }
        var event = selectionEvent(item, review);
        if (!input.contextDigest().equals(event.movementDigest())) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_CONTEXT_CHANGED");
        }
        verifyCounterEvidence(taskId, itemId, input, review, task);
        long after = input.reviewVersion() + 1;
        recordAcceptance(input, current, after, itemId, taskId, review, event);
        // The legacy payload argument re-read the review row here, before finishEvidence bumped
        // the task version; the read keeps that exact position.
        var accepted = SelectionViews.reviewState(review(item));
        LOG.info("Selected evidence accepted for task {} item {} by actor {}.", taskId, itemId, actor.id());
        return finishEvidence(
                actor,
                current,
                task,
                key,
                "ACCEPT_SELECTED",
                fingerprint,
                new SelectionViews.EvidenceAcceptanceReply(
                        accepted, Long.toString(task.id()), Long.toString(itemId), version + 1));
    }

    private void verifyCounterEvidence(long taskId, long itemId, InventoryEvidenceInput.Acceptance input,
            InventorySelectionRepository.Review review, InventoryTaskRepository.Task task) {
        var rows = selections.observations(taskId, itemId, input.recheckGeneration());
        for (var raw : rows) {
            if (List.of("DUPLICATE", "EXPIRED").contains(raw.outcome())) {
                continue;
            }
            boolean selected = raw.id() == review.observationId();
            if (selected) {
                retention(raw, instant(review.verifiedObservedAt()));
            } else {
                if (!selections.hasCounterDisposition(raw.id(), review.observationId(), input.reviewVersion())) {
                    throw new InventoryFailure(409, "INVENTORY_REVIEW_UNDECIDED_EVIDENCE");
                }
            }
            var subjects = selections.subjectStates(raw.id());
            var required = requiredDimensions(task, raw);
            if (!subjects.stream()
                            .map(row -> row.dimension())
                            .collect(java.util.stream.Collectors.toSet())
                            .containsAll(required)
                    || subjects.stream()
                            .anyMatch(
                                    row ->
                                            !List.of("CLOSED", "TRANSFERRED")
                                                    .contains(row.subjectStatus()))) {
                throw new InventoryFailure(409, "INVENTORY_REVIEW_UNRESOLVED_DIMENSIONS");
            }
        }
    }

    private void recordAcceptance(InventoryEvidenceInput.Acceptance input,
            RequisitionActorContext.Current current, long after, long itemId, long taskId,
            InventorySelectionRepository.Review review, InventorySelectionRepository.Event event) {
        db.update(
                "UPDATE fams_inventory_item_review SET"
                    + " review_status='ACCEPTED',reviewed_asset_version=?,reason=?,evidence=?,reviewer_account_id=?,"
                    + "reviewer_username=?,reviewed_at=?,version=?"
                    + " WHERE item_id=? AND recheck_generation=? AND version=?",
                input.assetVersion(),
                input.reason(),
                input.evidence(),
                current.id(),
                current.username(),
                now(),
                after,
                itemId,
                input.recheckGeneration(),
                input.reviewVersion());
        db.update(
                "INSERT INTO"
                    + " fams_inventory_selection_event(item_id,recheck_generation,review_version,task_id,"
                    + "observation_id,review_status,verified_observed_at,time_source,reviewed_asset_version,"
                    + "physical_snapshot_json,movement_digest,movement_count,reason,evidence,actor_account_id,"
                    + "actor_username,recorded_at)"
                    + " VALUES (?,?,?,?,?,'ACCEPTED',?,?,?,?,?,?,?,?,?,?,?)",
                itemId,
                input.recheckGeneration(),
                after,
                taskId,
                review.observationId(),
                review.verifiedObservedAt(),
                event.timeSource(),
                input.assetVersion(),
                event.physicalSnapshotJson(),
                event.movementDigest(),
                event.movementCount(),
                input.reason(),
                input.evidence(),
                current.id(),
                current.username(),
                now());
    }

    private java.util.Set<String> requiredDimensions(Task task, Observation observation) {
        return differences.requiredDimensions(task.id(), instant(task.publishedAt()),
                new DimensionEvidence(observation.itemId(), observation.recheckGeneration(), observation.outcome(),
                        observation.receiptJson(), observation.factsJson()));
    }

    private boolean special(String dimension) {
        return List.of("CONFLICT", "OLD_ASSIGNMENT", "TIME").contains(dimension);
    }

    private Observation observation(long task, long item, long id, long generation) {
        var row = selections.observation(task, item, id, generation);
        if (!List.of(
                        "ACCEPTED",
                        "DIFFERENCE_REVIEW",
                        "CONFLICT_REVIEW",
                        "OLD_ASSIGNMENT_REVIEW",
                        "TIME_REVIEW")
                .contains(row.outcome())) {
            throw new InventoryFailure(409, "INVENTORY_SELECTION_EVIDENCE_INELIGIBLE");
        }
        return row;
    }

    private Event selectionEvent(Item item, Review review) {
        var event = selections.event(item.id(), item.recheckGeneration(), review.version());
        if (event == null || !"SELECTED".equals(event.reviewStatus())) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_SELECTION_REQUIRED");
        }
        return event;
    }

    private void retention(Observation observation, Instant verified) {
        if (observation.calibratedPersistedAt() == null) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
        var calibration = selections.sharedCalibration(observation.calibrationId());
        Instant first = instant(observation.firstPersistedAt());
        if (calibration == null || !instant(observation.clientExpiresAt())
                .equals(first.plus(java.time.Duration.ofHours(72)))) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
        var elapsed = java.time.Duration.between(instant(calibration.clientTime()), first);
        var offset =
                java.time.Duration.between(
                                instant(calibration.clientTime()),
                                instant(calibration.serverTime()))
                        .abs();
        if (elapsed.isNegative()
                || elapsed.compareTo(java.time.Duration.ofHours(72)) > 0
                || offset.compareTo(java.time.Duration.ofMinutes(5)) > 0) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
        Instant persisted = instant(observation.calibratedPersistedAt());
        Instant received = instant(observation.receivedAt());
        if (!received.isBefore(persisted.plus(java.time.Duration.ofHours(72)))
                || persisted.isAfter(received.plusSeconds(2))
                || verified.isAfter(persisted.plusSeconds(2))) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
    }

    private void guardReview(
            Actor actor,
            Current current,
            Task task,
            Item item,
            Review review,
            long generation,
            long reviewVersion) {
        if (review == null
                || review.version() != reviewVersion
                || item.recheckGeneration() != generation
                || !List.of("SELECTED", "ACCEPTED").contains(review.reviewStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", review);
        }
    }

    private void rejectSubject(Actor actor, Current current, Task task, Subject row, String code) {
        rejectSubject(actor, current, task, code,
                new SubjectConflict(row.reviewerUsername(), row.reviewedAt(), row.subjectStatus(),
                        java.util.Objects.toString(row.method(), ""), row.version(), "/differences"));
    }

    private void rejectSubject(Actor actor, Current current, Task task, Disposition row, String code) {
        rejectSubject(actor, current, task, code,
                new SubjectConflict(row.actorUsername(), row.recordedAt(), row.disposition(),
                        "REJECTED".equals(row.disposition()) ? "REJECT_EVIDENCE" : "SUPPLEMENTAL",
                        row.version(), "/items/" + row.itemId() + "/evidence-dispositions"));
    }

    private void rejectSubject(Actor actor, Current current, Task task, String code, SubjectConflict conflict) {
        var fields = new LinkedHashMap<String, String>();
        if (conflict.actor() != null) {
            fields.put("processedBy", conflict.actor());
        }
        if (conflict.time() != null) {
            fields.put("processedAt", instant(conflict.time()).toString());
        }
        fields.put("result", conflict.result());
        fields.put("method", conflict.method());
        fields.put("subjectVersion", Long.toString(conflict.version()));
        fields.put("taskVersion", Long.toString(task.version()));
        fields.put("readOnlyUrl", InventoryReviewLinks.task(actor, task.id()) + conflict.path());
        reviewAudit.review(actor, current, task, "INVENTORY_SELECTION_CONFLICT_REJECTED", Map.of("code", code, "fields", fields));
        throw new InventoryReviewConflict(code, fields);
    }

    private record SubjectConflict(String actor, LocalDateTime time, String result, String method, long version,
            String path) {}

    private void guard(
            Actor actor,
            Current current,
            Task task,
            Item item,
            Review review,
            long taskVersion,
            long generation,
            long reviewVersion,
            long assetVersion,
            String expectedDigest) {
        guardReview(actor, current, task, item, review, generation, reviewVersion);
        if (task.version() != taskVersion
                || !List.of("IN_PROGRESS", "WAITING_REVIEW").contains(task.taskStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_TASK_CHANGED", review);
        }
        if (!assets.matchesVersion(item.assetId(), assetVersion)) {
            reject(actor, current, task, "INVENTORY_REVIEW_ASSET_CHANGED", review);
        }
        if (!digest(context(task, item)).equals(expectedDigest)) {
            reject(actor, current, task, "INVENTORY_REVIEW_CONTEXT_CHANGED", review);
        }
    }

    /** Replays a stored receipt into the typed exit of its own operation (JAVA-16a blueprint). */
    private <T> T original(
            Actor actor,
            Current current,
            Task task,
            UUID key,
            String operation,
            String fingerprint,
            Class<T> type) {
        var row = selections.receipt(task.id(), current.id(), operation, key);
        if (row == null) {
            return null;
        }
        if (!fingerprint.equals(row.payloadSha256())) {
            reject(actor, current, task, "INVENTORY_REVIEW_IDEMPOTENCY_CONFLICT", null);
        }
        return json.readValue(row.responseJson(), type);
    }

    /**
     * Persists the already assembled reply. The caller builds it in place of the legacy
     * LinkedHashMap merge (payload keys, then taskId/itemId/version), which read no row, so the
     * UPDATE/audit/receipt order below is the frozen one.
     */
    private <T> T finishEvidence(
            Actor actor,
            Current current,
            Task task,
            UUID key,
            String operation,
            String fingerprint,
            T response) {
        db.update(
                "UPDATE fams_inventory_task SET version=version+1,updated_at=? WHERE id=?",
                now(),
                task.id());
        reviewAudit.review(actor, current, task, operation, response);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_review_receipt(task_id,actor_account_id,operation,request_id,payload_sha256,"
                    + "response_json,created_at)"
                    + " VALUES (?,?,?,?,?,?,?)",
                task.id(),
                current.id(),
                operation,
                key.toString(),
                fingerprint,
                json.writeValueAsString(response),
                now());
        return response;
    }

    private AssetInventoryReviewPort.Context context(
            Task task, Item item) {
        var value =
                assets.contexts(
                                List.of(item.assetId()),
                                instant(task.publishedAt()))
                        .get(item.assetId());
        if (value == null) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_ASSET_UNAVAILABLE");
        }
        return value;
    }

    private Map<String, Object> physical(AssetInventoryReviewPort.Context context) {
        var tree = json.readTree(context.snapshotJson());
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
            var node = tree.path(field);
            result.put(field, node.isMissingNode() || node.isNull() ? null : node.asText());
        }
        return result;
    }

    private String digest(AssetInventoryReviewPort.Context context) {
        // Record component order and sorted physical keys are deterministic across fresh JVMs.
        return hash(
                json.writeValueAsString(physical(context))
                        + "\n"
                        + json.writeValueAsString(context.movements()));
    }

    private Item item(long task, long item) {
        return tasks.lockedItem(task, item);
    }

    private Review review(Item item) {
        return selections.review(item.id(), item.recheckGeneration());
    }

    private void reject(
            Actor actor,
            Current current,
            Task task,
            String code,
            Review review) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("taskVersion", Long.toString(task.version()));
        fields.put("readOnlyUrl", InventoryReviewLinks.task(actor, task.id()));
        fields.put(
                "result", review == null ? task.taskStatus() : review.reviewStatus());
        if (review != null) {
            fields.put("processedBy", review.reviewerUsername());
            fields.put("processedAt", instant(review.reviewedAt()).toString());
            fields.put("reviewVersion", Long.toString(review.version()));
        }
        reviewAudit.review(
                actor,
                current,
                task,
                "INVENTORY_SELECTION_CONFLICT_REJECTED",
                Map.of("code", code, "fields", fields));
        throw new InventoryReviewConflict(code, fields);
    }


    private String hash(String value) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            value.getBytes(
                                                    java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private Instant instant(LocalDateTime value) {
        return value.toInstant(ZoneOffset.UTC);
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MILLIS));
    }
}
