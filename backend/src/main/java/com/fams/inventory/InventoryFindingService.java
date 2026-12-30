package com.fams.inventory;

import com.fams.asset.AssetInventoryReadPort;
import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.inventory.InventoryNormalReviewRepository.Observation;
import com.fams.inventory.InventorySelectionRepository.Subject;
import com.fams.inventory.InventoryTaskRepository.Task;
import com.fams.inbound.InventoryInboundPort;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Finding closure follows authoritative cards and actual inbound acceptance, never free-text
 * progress.
 */
@Service
@Profile("fams-product")
public class InventoryFindingService {
    private static final Logger LOG = LoggerFactory.getLogger(InventoryFindingService.class);
    private final JdbcTemplate db;
    private final InventoryTaskRepository tasks;
    private final InventoryNormalReviewRepository reads;
    private final InventorySelectionRepository selections;
    private final InventoryFindingRepository findings;
    private final ObjectMapper json;
    private final RequisitionActorContext actors;
    private final AssetInventoryReviewPort assets;
    private final AssetInventoryReadPort cards;
    private final InventoryInboundPort inbounds;
    private final Clock clock;

    /**
     * Injects the collaborators the finding review flow needs.
     *
     * @param db reads and writes the observation, review subject, decision, link and receipt tables
     * @param tasks locks inventory tasks
     * @param reads reads finding observations and recollection candidates
     * @param selections reads review subjects and locked receipts
     * @param findings reads decisions, links and recollections
     * @param json projects the flat finding wire and serializes stored receipt texts
     * @param actors revalidates the caller session and proves the ASSET_ADMIN role
     * @param assets proves the owner version of a duplicate asset card still matches
     * @param cards identifies an asset by code and reads its authoritative current snapshot
     * @param inbounds resolves and validates the formal inbound acceptance a finding is linked to
     * @param clock stamps every persisted decision instant
     */
    public InventoryFindingService(
            JdbcTemplate db,
            InventoryTaskRepository tasks,
            InventoryNormalReviewRepository reads,
            InventorySelectionRepository selections,
            InventoryFindingRepository findings,
            ObjectMapper json,
            RequisitionActorContext actors,
            AssetInventoryReviewPort assets,
            AssetInventoryReadPort cards,
            InventoryInboundPort inbounds,
            Clock clock) {
        this.db = db;
        this.tasks = tasks;
        this.reads = reads;
        this.selections = selections;
        this.findings = findings;
        this.json = json;
        this.actors = actors;
        this.assets = assets;
        this.cards = cards;
        this.inbounds = inbounds;
        this.clock = clock;
    }

    /**
     * Searches the candidates an admin may bind a finding to. A non-blank receipt number switches to
     * the formal-inbound lookup and returns at most one FORMAL_INBOUND target; otherwise the asset code
     * drives a card lookup and returns at most one DUPLICATE_ASSET target read from the authoritative
     * current snapshot. An unmatched search is an empty list, never an error, because the admin still
     * has to be able to close the finding as NON_ENTERPRISE.
     *
     * @param actor caller who must hold the ASSET_ADMIN role
     * @param taskId inventory task the finding belongs to; locked but not written
     * @param assetCode asset code to search, trimmed before the lookup
     * @param receiptNumber formal inbound receipt number, or null to search by asset code only
     * @return the single matching target, or an empty list when nothing matches
     * @throws InventoryFailure 403 INVENTORY_REVIEW_ADMIN_REQUIRED without the ASSET_ADMIN role, or
     *     404 INVENTORY_REVIEW_TASK_NOT_FOUND when the task is missing, DRAFT or DELETED
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public FindingViews.FindingTargets targets(
            Actor actor, long taskId, String assetCode, String receiptNumber) {
        InventoryReviewAccess.requireAdmin(actors, actor);
        InventoryReviewAccess.lockTask(tasks, taskId);
        if (receiptNumber != null && !receiptNumber.isBlank()) {
            var row = inbounds.find(actor, receiptNumber.strip(), assetCode.strip());
            return new FindingViews.FindingTargets(
                    row == null
                            ? List.of()
                            : List.of(
                                    FindingViews.formalInboundTarget(
                                            row.assetId(),
                                            row.assetCode(),
                                            row.version(),
                                            row.receiptId(),
                                            receiptNumber.strip(),
                                            row.status())));
        }
        var rows = cards.identify("CODE", assetCode.strip());
        if (rows.isEmpty()) {
            return new FindingViews.FindingTargets(List.of());
        }
        String id = rows.getFirst().id();
        String snapshot = cards.currentSnapshot(Long.parseLong(id));
        if (snapshot == null) {
            return new FindingViews.FindingTargets(List.of());
        }
        var row = json.readTree(snapshot);
        LOG.debug("Finding targets searched for task {} code {} receipt {}.", taskId, assetCode, receiptNumber);
        return new FindingViews.FindingTargets(
                List.of(
                        FindingViews.duplicateAssetTarget(
                                id,
                                row.path("assetCode").asText(),
                                row.path("name").asText(),
                                row.path("version").asLong())));
    }

    /**
     * Assembles the finding review page of one observation. The subject is the empty/full union, so a
     * finding that was never prepared is emitted as a zero-key object rather than an all-null row. The
     * read order stays frozen - FINDING subject, decision history, TIME subjects, recollections, history
     * count - because the history is capped at the newest 100 decisions while the total still counts
     * every one.
     *
     * @param actor caller who must hold the ASSET_ADMIN role
     * @param taskId inventory task the finding belongs to
     * @param observationId finding observation, which must be unassigned and in FINDING_REVIEW or
     *     TIME_REVIEW
     * @return TIME subjects, recollections, task version, the observation row, the FINDING subject
     *     projection, the newest decision history and its total
     * @throws InventoryFailure 403 INVENTORY_REVIEW_ADMIN_REQUIRED without the ASSET_ADMIN role, 404
     *     INVENTORY_REVIEW_TASK_NOT_FOUND when the task is missing, DRAFT or DELETED, or 404
     *     INVENTORY_FINDING_NOT_FOUND when the observation is not an unassigned finding of this task
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public FindingViews.FindingDetail detail(Actor actor, long taskId, long observationId) {
        InventoryReviewAccess.requireAdmin(actors, actor);
        var task = InventoryReviewAccess.lockTask(tasks, taskId);
        var observation = observation(taskId, observationId);
        var subject = selections.findingSubject(observationId, "FINDING", false);
        var history = findings.history(observationId);
        var timeSubject = selections.findingSubject(observationId, "TIME", false);
        var recollections = findings.recollections(observationId);
        long historyTotal = findings.historyCount(observationId);
        LOG.debug("Finding detail requested for task {} observation {}.", taskId, observationId);
        return new FindingViews.FindingDetail(
                timeSubject == null ? List.of() : List.of(FindingViews.subject(timeSubject)),
                recollections.stream().map(FindingViews::decisionRecollection).toList(),
                task.version(),
                FindingViews.observation(json, observation),
                subject == null ? FindingViews.noSubject() : FindingViews.subject(subject),
                history.stream().map(FindingViews::decisionHistory).toList(),
                historyTotal);
    }

    /**
     * Decides one finding subject. The operation key FINDING:{observationId} plus the request id makes
     * the call idempotent: a stored receipt with the same fingerprint replays, a different one is
     * rejected as an idempotency conflict. Closure never trusts free text - NON_ENTERPRISE closes
     * without a target, DUPLICATE_ASSET closes only against a card whose owner version still matches,
     * and LINK_INBOUND derives the status from the actual inbound acceptance: CLOSED for an accepted
     * item on an active card, PROCESSING while the acceptance is still open, OPEN when a refresh meets
     * a cancelled or rejected receipt. REFRESH_INBOUND is the only method allowed to re-decide a
     * PROCESSING subject and must point at the same link.
     *
     * <p>State impact: the FINDING subject row is updated to the new status and version, a decision row
     * and, for a targeted method, a finding link row are appended, the task version is bumped, the
     * decision is audited as INVENTORY_FINDING_DECIDED and stored as the review receipt.
     *
     * @param actor caller who must hold the ASSET_ADMIN role
     * @param taskId inventory task the finding belongs to
     * @param observationId finding observation to decide
     * @param version task version the caller read, compared against the locked task row
     * @param key client request id used for the review receipt
     * @param input method, subject version, reason, evidence and the optional asset, inbound receipt
     *     and owner version of the chosen target
     * @return receipt with the task id, observation id, the bumped task version, the new subject
     *     version and the resulting subject status
     * @throws InventoryReviewConflict INVENTORY_REVIEW_IDEMPOTENCY_CONFLICT when the request id was
     *     already used with a different payload, INVENTORY_REVIEW_TASK_CHANGED when the task version
     *     differs or the task is not IN_PROGRESS or WAITING_REVIEW, or
     *     INVENTORY_REVIEW_VERSION_CONFLICT when the subject version differs or the subject is already
     *     CLOSED or TRANSFERRED; all are audited and do not roll the transaction back
     * @throws InventoryFailure 403 INVENTORY_REVIEW_ADMIN_REQUIRED without the ASSET_ADMIN role, 404
     *     INVENTORY_REVIEW_TASK_NOT_FOUND or INVENTORY_FINDING_NOT_FOUND, 400
     *     INVENTORY_REVIEW_METHOD_INVALID for an unknown method, 400
     *     INVENTORY_FINDING_TARGET_INVALID when the target fields do not match the method, 409
     *     INVENTORY_FINDING_PREPARATION_REQUIRED when no FINDING subject exists yet, 409
     *     INVENTORY_FINDING_PROGRESS_REQUIRED when a PROCESSING subject is re-decided without
     *     REFRESH_INBOUND, 409 INVENTORY_REVIEW_ASSET_CHANGED for a moved duplicate card, 409
     *     INVENTORY_FINDING_LINK_REQUIRED when a refresh does not match the previous link, 409
     *     INVENTORY_FINDING_OWNER_CHANGED for a moved or refused inbound owner, or 409
     *     INVENTORY_FINDING_ALREADY_LINKED when the asset is already linked to another finding
     */
    @Transactional(
        isolation = Isolation.REPEATABLE_READ,
        rollbackFor = Exception.class,
        noRollbackFor = InventoryReviewConflict.class)
    public FindingViews.DecisionReceipt decide(
            Actor actor,
            long taskId,
            long observationId,
            long version,
            UUID key,
            InventoryFindingInput.Decision input) {
        var current = InventoryReviewAccess.requireAdmin(actors, actor);
        var task = InventoryReviewAccess.lockTask(tasks, taskId);
        observation(taskId, observationId);
        String operation = "FINDING:" + observationId;
        String hash = hash(version, input);
        var prior = selections.receipt(taskId, current.id(), operation, key);
        if (prior != null) {
            if (!hash.equals(prior.payloadSha256())) {
                reject(actor, current, task, "INVENTORY_REVIEW_IDEMPOTENCY_CONFLICT", null);
            }
            return json.readValue(prior.responseJson(), FindingViews.DecisionReceipt.class);
        }
        var subject = selections.findingSubject(observationId, "FINDING", true);
        if (subject == null) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_PREPARATION_REQUIRED");
        }
        if (task.version() != version
                || !List.of("IN_PROGRESS", "WAITING_REVIEW").contains(task.taskStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_TASK_CHANGED", subject);
        }
        if (subject.version() != input.subjectVersion()
                || List.of("CLOSED", "TRANSFERRED").contains(subject.subjectStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", subject);
        }
        var previous = findings.lockedLatestLink(observationId);
        if ("PROCESSING".equals(subject.subjectStatus())
                && previous != null
                && !"REFRESH_INBOUND".equals(input.method())) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_PROGRESS_REQUIRED");
        }
        var resolution = resolveFinding(input, previous, actor, observationId);
        long after = input.subjectVersion() + 1;
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        writeFindingDecision(input, current, now, after, observationId, taskId, resolution);
        linkFinding(observationId, after, taskId, now, resolution, input);
        db.update(
                "UPDATE fams_inventory_task SET version=version+1,updated_at=? WHERE id=?",
                now,
                taskId);
        var result =
                new FindingViews.DecisionReceipt(
                        Long.toString(taskId),
                        Long.toString(observationId),
                        version + 1,
                        after,
                        resolution.status());
        audit(actor, current, task, "INVENTORY_FINDING_DECIDED", result);
        db.update(
                "INSERT INTO fams_inventory_review_receipt(task_id,actor_account_id,operation,"
                    + " request_id,payload_sha256,response_json,created_at) VALUES (?,?,?,?,?,?,?)",
                taskId,
                current.id(),
                operation,
                key.toString(),
                hash,
                json.writeValueAsString(result),
                now);
        LOG.info("Finding decision committed for observation {} by actor {}.", observationId, actor.id());
        return result;
    }

    private record FindingResolution(String status, String kind, long assetVersion) { }

    private FindingResolution resolveFinding(InventoryFindingInput.Decision input,
            InventoryFindingRepository.Link previous, RequisitionActorContext.Actor actor, long observationId) {
        return switch (input.method()) {
            case "NON_ENTERPRISE" -> {
                if (input.assetId() != null || input.inboundReceiptId() != null || input.ownerVersion() != null) {
                    throw new InventoryFailure(400, "INVENTORY_FINDING_TARGET_INVALID");
                }
                yield new FindingResolution("CLOSED", null, 0);
            }
            case "DUPLICATE_ASSET" -> {
                if (input.assetId() == null || input.inboundReceiptId() != null || input.ownerVersion() == null) {
                    throw new InventoryFailure(400, "INVENTORY_FINDING_TARGET_INVALID");
                }
                if (!assets.matchesVersion(input.assetId(), input.ownerVersion())
                        || cards.currentSnapshot(input.assetId()) == null) {
                    throw new InventoryFailure(409, "INVENTORY_REVIEW_ASSET_CHANGED");
                }
                yield new FindingResolution("CLOSED", "DUPLICATE_ASSET", input.ownerVersion());
            }
            case "LINK_INBOUND", "REFRESH_INBOUND" -> resolveInbound(input, previous, actor, observationId);
            default -> throw new InventoryFailure(400, "INVENTORY_REVIEW_METHOD_INVALID");
        };
    }

    private FindingResolution resolveInbound(InventoryFindingInput.Decision input,
            InventoryFindingRepository.Link previous, Actor actor, long observationId) {
        if (input.assetId() == null || input.inboundReceiptId() == null || input.ownerVersion() == null) {
            throw new InventoryFailure(400, "INVENTORY_FINDING_TARGET_INVALID");
        }
        long asset = input.assetId();
        var refresh = requirePreviousInboundLink(input, previous, asset);
        var context = inbounds.context(actor, input.inboundReceiptId(), asset);
        if (context == null || context.version() != input.ownerVersion()) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_OWNER_CHANGED");
        }
        if (findings.hasLockedLinkForAnotherObservation(asset, observationId)) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_ALREADY_LINKED");
        }
        String status = "PROCESSING";
        if (List.of("CANCELLED", "REJECTED").contains(context.status())) {
            if (!refresh) {
                throw new InventoryFailure(409, "INVENTORY_FINDING_OWNER_CHANGED");
            }
            status = "OPEN";
        } else if (context.accepted() && "ACCEPTED".equals(context.itemStatus()) && "ACTIVE".equals(context.cardStage())) {
            status = "CLOSED";
        }
        return new FindingResolution(status, "FORMAL_INBOUND", context.assetVersion());
    }

    private boolean requirePreviousInboundLink(InventoryFindingInput.Decision input,
            InventoryFindingRepository.Link previous, long asset) {
        boolean refresh = "REFRESH_INBOUND".equals(input.method());
        if (refresh && (previous == null || !"FORMAL_INBOUND".equals(previous.linkKind())
                || previous.assetId() != asset || !input.inboundReceiptId().equals(previous.inboundReceiptId()))) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_LINK_REQUIRED");
        }
        return refresh;
    }

    private void writeFindingDecision(InventoryFindingInput.Decision input,
            RequisitionActorContext.Current current, Instant now, long after, long observationId, long taskId,
            FindingResolution resolution) {
        db.update(
                "UPDATE fams_inventory_review_subject SET subject_status=?,method=?,reason=?,"
                    + " evidence=?,reviewer_account_id=?,reviewer_username=?,reviewed_at=?,version=?"
                    + " WHERE observation_id=? AND dimension='FINDING'",
                resolution.status(),
                input.method(),
                input.reason().strip(),
                input.evidence().strip(),
                current.id(),
                current.username(),
                now,
                after,
                observationId);
        db.update(
                "INSERT INTO fams_inventory_review_decision(task_id,observation_id,dimension,"
                        + " before_version,after_version,method,subject_status,reason,evidence,"
                        + " reviewed_asset_version,actor_account_id,actor_username,occurred_at)"
                        + " VALUES (?,?,'FINDING',?,?,?,?,?,?,?,?,?,?)",
                taskId,
                observationId,
                input.subjectVersion(),
                after,
                input.method(),
                resolution.status(),
                input.reason().strip(),
                input.evidence().strip(),
                resolution.assetVersion(),
                current.id(),
                current.username(),
                now);
    }

    private void linkFinding(long observationId, long after, long taskId, Instant now,
            FindingResolution resolution, InventoryFindingInput.Decision input) {
        if (resolution.kind() != null) {
            db.update(
                    "INSERT INTO fams_inventory_finding_link(observation_id,dimension,"
                        + " decision_version,task_id,link_kind,asset_id,inbound_receipt_id,owner_version,"
                        + " created_at) VALUES (?,'FINDING',?,?,?,?,?,?,?)",
                    observationId,
                    after,
                    taskId,
                    resolution.kind(),
                    input.assetId(),
                    input.inboundReceiptId(),
                    input.ownerVersion(),
                    now);
        }
    }

    /**
     * Lists the unassigned FINDING_REVIEW observations a TIME_REVIEW finding may be recollected
     * against. Only observations of the same task that arrived after the original one and whose
     * calibrated observed time is at or after the original reception are eligible, so a recollection can
     * never borrow an earlier fact. Nothing is written.
     *
     * @param actor caller who must hold the ASSET_ADMIN role
     * @param taskId inventory task both observations belong to
     * @param observationId original TIME_REVIEW observation the recollection starts from
     * @param page one-based page number
     * @param size maximum number of observations per page
     * @return candidate observation rows in ascending observation id order, the total count and the
     *     paging echo
     * @throws InventoryFailure 403 INVENTORY_REVIEW_ADMIN_REQUIRED without the ASSET_ADMIN role, 404
     *     INVENTORY_REVIEW_TASK_NOT_FOUND when the task is missing, DRAFT or DELETED, 404
     *     INVENTORY_FINDING_NOT_FOUND when the observation is not an unassigned finding of this task,
     *     or 409 INVENTORY_FINDING_TIME_REQUIRED when its outcome is not TIME_REVIEW
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public FindingViews.ObservationPage recollectionTargets(
            Actor actor, long taskId, long observationId, int page, int size) {
        InventoryReviewAccess.requireAdmin(actors, actor);
        InventoryReviewAccess.lockTask(tasks, taskId);
        var original = observation(taskId, observationId);
        if (!"TIME_REVIEW".equals(original.outcome())) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_TIME_REQUIRED");
        }
        var rows = reads.recollectionTargets(taskId, observationId, original.receivedAt(), size, (page - 1L) * size);
        LOG.debug("Recollection targets requested for observation {} page {} size {}.", observationId, page, size);
        return new FindingViews.ObservationPage(
                rows.items().stream().map(row -> FindingViews.observation(json, row)).toList(),
                rows.total(), page, size);
    }

    /** Recollection resolves uncertainty without assigning a new timestamp to the original fact. */
    @Transactional(
        isolation = Isolation.REPEATABLE_READ,
        rollbackFor = Exception.class,
        noRollbackFor = InventoryReviewConflict.class)
    public FindingViews.RecollectionReceipt recollect(
            Actor actor,
            long taskId,
            long observationId,
            long version,
            UUID key,
            InventoryFindingInput.Recollection input) {
        var current = InventoryReviewAccess.requireAdmin(actors, actor);
        var task = InventoryReviewAccess.lockTask(tasks, taskId);
        var observation = observation(taskId, observationId);
        String operation = "FINDING_TIME:" + observationId;
        String fingerprint = hash(version, input);
        var prior = selections.receipt(taskId, current.id(), operation, key);
        if (prior != null) {
            if (!fingerprint.equals(prior.payloadSha256())) {
                reject(actor, current, task, "INVENTORY_REVIEW_IDEMPOTENCY_CONFLICT", null);
            }
            return json.readValue(prior.responseJson(), FindingViews.RecollectionReceipt.class);
        }
        if (!"TIME_REVIEW".equals(observation.outcome())) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_TIME_REQUIRED");
        }
        var subject = selections.findingSubject(observationId, "TIME", true);
        if (subject == null) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_PREPARATION_REQUIRED");
        }
        if (task.version() != version
                || !List.of("IN_PROGRESS", "WAITING_REVIEW").contains(task.taskStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_TASK_CHANGED", subject);
        }
        if (subject.version() != input.subjectVersion()
                || !List.of("OPEN", "PROCESSING").contains(subject.subjectStatus())) {
            reject(actor, current, task, "INVENTORY_REVIEW_VERSION_CONFLICT", subject);
        }
        var observed = requireCounterObservation(input, observationId, taskId, observation, task);
        long after = input.subjectVersion() + 1;
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        closeRecollectedSubject(input, current, now, after, observationId, taskId);
        linkRecollection(observationId, after, taskId, input, observed, now);
        var result =
                new FindingViews.RecollectionReceipt(
                        Long.toString(taskId),
                        Long.toString(observationId),
                        version + 1,
                        after,
                        "CLOSED",
                        "RECOLLECTED",
                        Long.toString(input.counterObservationId()),
                        "UNVERIFIED");
        audit(actor, current, task, "INVENTORY_FINDING_TIME_RECOLLECTED", result);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_review_receipt(task_id,actor_account_id,operation,request_id,payload_sha256,"
                    + "response_json,created_at)"
                    + " VALUES (?,?,?,?,?,?,?)",
                taskId,
                current.id(),
                operation,
                key.toString(),
                fingerprint,
                json.writeValueAsString(result),
                now);
        LOG.info("Observation recollection committed for observation {} actor {}.", observationId, actor.id());
        return result;
    }

    private Instant requireCounterObservation(InventoryFindingInput.Recollection input, long observationId,
            long taskId, InventoryNormalReviewRepository.Observation observation,
            InventoryTaskRepository.Task task) {
        if (input.counterObservationId() == observationId) {
            throw new InventoryFailure(400, "INVENTORY_FINDING_RECOLLECTION_INVALID");
        }
        var counter = reads.findingObservation(taskId, input.counterObservationId(), true);
        if (counter == null) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_RECOLLECTION_INVALID");
        }
        if (counter.calibratedObservedAt() == null
                || counter.calibratedPersistedAt() == null) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
        var observed = counter.calibratedObservedAt().toInstant(ZoneOffset.UTC);
        var persisted = counter.calibratedPersistedAt().toInstant(ZoneOffset.UTC);
        var received = counter.receivedAt().toInstant(ZoneOffset.UTC);
        if (observed.isBefore(observation.receivedAt().toInstant(ZoneOffset.UTC))) {
            throw new InventoryFailure(409, "INVENTORY_FINDING_RECOLLECTION_INVALID");
        }
        if (observed.isBefore(task.publishedAt().toInstant(ZoneOffset.UTC))
                || observed.isAfter(persisted.plusSeconds(2))
                || persisted.isAfter(received.plusSeconds(2))
                || !received.isBefore(persisted.plus(java.time.Duration.ofHours(72)))) {
            throw new InventoryFailure(409, "INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
        return observed;
    }

    private void closeRecollectedSubject(InventoryFindingInput.Recollection input,
            RequisitionActorContext.Current current, Instant now, long after, long observationId, long taskId) {
        db.update(
                "UPDATE fams_inventory_review_subject SET"
                    + " subject_status='CLOSED',method='RECOLLECTED',"
                    + " reason=?,evidence=?,reviewer_account_id=?,reviewer_username=?,reviewed_at=?,version=?"
                    + " WHERE observation_id=? AND dimension='TIME'",
                input.reason().strip(),
                input.evidence().strip(),
                current.id(),
                current.username(),
                now,
                after,
                observationId);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_review_decision(task_id,observation_id,dimension,before_version,"
                    + "after_version,method,subject_status,reason,evidence,reviewed_asset_version,actor_account_id,"
                    + "actor_username,occurred_at)"
                    + " VALUES (?,?,'TIME',?,?,'RECOLLECTED','CLOSED',?,?,0,?,?,?)",
                taskId,
                observationId,
                input.subjectVersion(),
                after,
                input.reason().strip(),
                input.evidence().strip(),
                current.id(),
                current.username(),
                now);
    }

    private void linkRecollection(long observationId, long after, long taskId,
            InventoryFindingInput.Recollection input, Instant observed, Instant now) {
        db.update(
                "INSERT INTO"
                    + " fams_inventory_finding_recollection(observation_id,dimension,decision_version,task_id,"
                    + "counter_observation_id,counter_observed_at,created_at)"
                    + " VALUES (?,'TIME',?,?,?,?,?)",
                observationId,
                after,
                taskId,
                input.counterObservationId(),
                observed,
                now);
        db.update(
                "UPDATE fams_inventory_task SET version=version+1,updated_at=? WHERE id=?",
                now,
                taskId);
    }

    private Observation observation(long task, long id) {
        var observation = reads.findingObservation(task, id, false);
        if (observation == null) {
            throw new InventoryFailure(404, "INVENTORY_FINDING_NOT_FOUND");
        }
        return observation;
    }

    private void reject(
            Actor actor,
            Current current,
            Task task,
            String code,
            Subject subject) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("taskVersion", Long.toString(task.version()));
        fields.put("result", subject == null ? task.taskStatus() : subject.subjectStatus());
        if (subject != null && subject.reviewerUsername() != null) {
            fields.put("processedBy", subject.reviewerUsername());
            fields.put("processedAt", subject.reviewedAt().toInstant(ZoneOffset.UTC).toString());
        }
        fields.put(
                "readOnlyUrl", InventoryReviewLinks.task(actor, task.id()) + "/findings");
        audit(
                actor,
                current,
                task,
                "INVENTORY_FINDING_CONFLICT_REJECTED",
                Map.of("code", code, "fields", fields));
        throw new InventoryReviewConflict(code, fields);
    }

    private void audit(
            Actor actor, Current current, Task task, String action, Object detail) {
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        String body = json.writeValueAsString(detail);
        db.update(
                "INSERT INTO fams_inventory_task_event(task_id,actor_account_id,action,detail_json,"
                        + " occurred_at) VALUES (?,?,?,?,?)",
                task.id(),
                current.id(),
                action,
                body,
                now);
        db.update(
                "INSERT INTO fams_audit_event(request_id,actor_account_id,actor_role,action,"
                    + " resource_type,resource_id,before_version,after_version,occurred_at,detail_json)"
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
                now,
                body);
    }

    private String hash(long version, Object input) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            (version + "\n" + json.writeValueAsString(input))
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
