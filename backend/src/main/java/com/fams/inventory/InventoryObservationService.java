package com.fams.inventory;

import com.fams.asset.AssetInventoryReadPort;
import com.fams.auth.InventoryIdentityPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.inventory.InventoryTaskRepository.Item;
import com.fams.inventory.InventoryTaskRepository.Task;
import com.fams.persistence.StoredFingerprint;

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
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Append-only observations; task locking is shared with publication, assignment and termination.
 */
@Service
@Profile("fams-product")
public class InventoryObservationService {
    private static final Logger LOG = LoggerFactory.getLogger(InventoryObservationService.class);
    private final JdbcTemplate db;
    private final InventoryTaskRepository tasks;
    private final InventoryObservationRepository observations;
    private final ObjectMapper json;
    private final RequisitionActorContext actors;
    private final InventoryIdentityPort identities;
    private final AssetInventoryReadPort assets;
    private final Clock clock;
    private final InventoryLateEvidencePort late;
    private final org.springframework.beans.factory.ObjectProvider<
                    com.fams.attachment.AttachmentEvidencePort>
            attachments;

    /**
     * Injects the collaborators the append-only observation flow needs.
     *
     * @param db appends observations and updates the corresponding task and evidence state
     * @param tasks reads and locks the task, item and participant state
     * @param observations reads stored observation identity, time samples and evidence
     * @param json serializes observation payloads into the digests and stored receipt texts
     * @param actors revalidates the caller session under the task lock
     * @param identities resolves the device binding id behind the caller session
     * @param assets identifies an asset by tag or code for the lookup exits
     * @param clock stamps calibration, reception and every persisted instant
     * @param late appends terminal-task evidence for the late supplemental review domain
     * @param attachments optional evidence port used to check and discard event photos
     */
    public InventoryObservationService(
            JdbcTemplate db,
            InventoryTaskRepository tasks,
            InventoryObservationRepository observations,
            ObjectMapper json,
            RequisitionActorContext actors,
            InventoryIdentityPort identities,
            AssetInventoryReadPort assets,
            Clock clock,
            InventoryLateEvidencePort late,
            org.springframework.beans.factory.ObjectProvider<
                            com.fams.attachment.AttachmentEvidencePort>
                    attachments) {
        this.db = db;
        this.tasks = tasks;
        this.observations = observations;
        this.json = json;
        this.actors = actors;
        this.identities = identities;
        this.assets = assets;
        this.clock = clock;
        this.late = late;
        this.attachments = attachments;
    }

    /**
     * Records one clock calibration sample of the caller's device and returns the server instant that
     * later observations calibrate against. The row is append-only: it never updates an earlier sample
     * and it is not tied to a task, so the same device can calibrate repeatedly.
     *
     * @param actor caller whose session is revalidated under lock and whose binding id is stored
     * @param input device id and client instant of this calibration sample
     * @return calibration id, server time and echoed client time
     * @throws InventoryFailure 400 INVENTORY_TIME_INVALID when the client time is outside the
     *     2000-01-01..2100-01-01 window or carries sub-millisecond precision
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ, rollbackFor = Exception.class)
    public SealViews.CalibrationResult calibrate(
            RequisitionActorContext.Actor actor, InventoryObservationInput.Calibration input) {
        var current = actors.revalidateLocked(actor);
        Long binding = identities.bindingId(actor);
        Instant now = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        requireTime(input.clientTime());
        String id = UUID.randomUUID().toString();
        db.update(
                "INSERT INTO"
                    + " fams_inventory_clock_calibration(id,actor_account_id,binding_id,device_id,client_time,"
                    + "server_time)"
                    + " VALUES (?,?,?,?,?,?)",
                id,
                current.id(),
                binding,
                input.deviceId().toString(),
                Timestamp.from(input.clientTime()),
                Timestamp.from(now));
        LOG.info("Inventory clock calibration recorded by actor {}.", actor.id());
        return new SealViews.CalibrationResult(id, now.toString(), input.clientTime().toString());
    }

    /**
     * Resolves a scanned tag or typed code to its inventory position without recording anything. The
     * five outcomes are advisory, never a surplus verdict: INVALID_TAG for a malformed scan value,
     * UNVERIFIED when no asset matches, TASK_OUTSIDE when the asset is not in this task, NOT_ASSIGNED
     * when the item belongs to another executor, and ASSIGNED with the item id, its three version
     * components and the stored snapshot.
     *
     * @param actor caller whose session is revalidated under the task lock
     * @param task inventory task the lookup is scoped to
     * @param source lookup kind, either SCAN or CODE
     * @param value tag text or asset code, at most 256 characters
     * @return identification result carrying only the keys of its own outcome kind
     * @throws InventoryFailure 400 INVENTORY_LOOKUP_INVALID when the source is neither SCAN nor CODE
     *     or the value is blank or longer than 256 characters, 404 INVENTORY_TASK_NOT_FOUND for an
     *     unknown task, 403 INVENTORY_PARTICIPATION_REVOKED for a revoked participant, or 403
     *     INVENTORY_PARTICIPATION_REQUIRED for a caller who is neither an admin nor a participant
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SealViews.Identification identify(
            RequisitionActorContext.Actor actor, long taskId, String source, String value) {
        LOG.debug("Asset identification lookup requested for task {} source {}.", taskId, source);
        return identify(actor, taskId, source, value, false);
    }

    /**
     * Same identification as {@link #identify} plus the tag-recognition side effect: an ASSIGNED SCAN
     * lookup on a collecting task upserts fams_inventory_tag_recognition for the item's current tag
     * version, keeping the earlier recognized_at on a duplicate key so the first recognition wins.
     *
     * @param actor caller whose session is revalidated under the task lock
     * @param task inventory task the lookup is scoped to
     * @param source lookup kind, either SCAN or CODE
     * @param value tag text or asset code, at most 256 characters
     * @return identification result carrying only the keys of its own outcome kind
     * @throws InventoryFailure 400 INVENTORY_LOOKUP_INVALID when the source is neither SCAN nor CODE
     *     or the value is blank or longer than 256 characters, 404 INVENTORY_TASK_NOT_FOUND for an
     *     unknown task, 403 INVENTORY_PARTICIPATION_REVOKED for a revoked participant, or 403
     *     INVENTORY_PARTICIPATION_REQUIRED for a caller who is neither an admin nor a participant
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ, rollbackFor = Exception.class)
    public SealViews.Identification identifyAndRecord(
            RequisitionActorContext.Actor actor, long taskId, String source, String value) {
        LOG.info("Observation identification recorded for task {} by actor {}.", taskId, actor.id());
        return identify(actor, taskId, source, value, true);
    }

    private SealViews.Identification identify(
            RequisitionActorContext.Actor actor, long taskId, String source, String value, boolean recordScan) {
        var current = actors.revalidateLocked(actor);
        var task = task(current, taskId);
        if (!List.of("SCAN", "CODE").contains(source) || value.isBlank() || value.length() > 256) {
            throw new InventoryFailure(400, "INVENTORY_LOOKUP_INVALID");
        }
        if ("SCAN".equals(source) && !value.matches("[A-Za-z0-9_-]{43}")) {
            return new SealViews.Identification(
                    "INVALID_TAG", "无效标签，请按资产编码或名称查询并填写手工原因；不认定盘盈。", null, null, null, null,
                    null, null, null);
        }
        var found = assets.identify(source, value);
        if (found.isEmpty()) {
            return new SealViews.Identification(
                    "UNVERIFIED", "未核实标签或编码；可记录待核实线索，不自动判盘盈。", null, null, null, null, null,
                    null, null);
        }
        var asset = found.getFirst();
        var item = tasks.itemForAsset(taskId, asset.id());
        if (item == null) {
            return new SealViews.Identification(
                    "TASK_OUTSIDE", null, asset.assetCode(), asset.name(), null, null, null, null,
                    null);
        }
        if (!Objects.equals(item.executorAccountId(), current.id())) {
            return new SealViews.Identification(
                    "NOT_ASSIGNED", "该资产未分配给当前执行人。", null, null, null, null, null, null, null);
        }
        if (recordScan && "SCAN".equals(source)
                && List.of("IN_PROGRESS", "WAITING_REVIEW").contains(task.taskStatus())) {
            db.update("""
                    INSERT INTO fams_inventory_tag_recognition
                        (item_id,recheck_generation,tag_version,tag_issued_at,actor_account_id,recognized_at)
                    SELECT ?,?,t.tag_version,t.issued_at,?,? FROM fams_asset_tag t
                    WHERE t.asset_id=? AND t.tag_version=? AND t.issued_at=?
                    ON DUPLICATE KEY UPDATE recognized_at=fams_inventory_tag_recognition.recognized_at
                    """, Long.toString(item.id()), item.recheckGeneration(), current.id(),
                    timestamp(clock.instant()), asset.id(), asset.tagVersion(), asset.issuedAt());
        }
        return new SealViews.Identification(
                "ASSIGNED",
                null,
                null,
                null,
                Long.toString(item.id()),
                item.assignmentVersion(),
                item.recheckGeneration(),
                item.assetVersion(),
                json.readTree(item.snapshotJson()));
    }

    /**
     * Appends one immutable observation and derives its review outcome. The client event id makes the
     * call idempotent: a matching prior row replays its stored receipt, while a differing actor,
     * binding or payload is rejected as a conflict. Time is calibrated first, then the outcome is
     * decided in a fixed order - TIME_REVIEW, EXPIRED, LATE_REVIEW for a terminal task, FINDING_REVIEW
     * without an item, OLD_ASSIGNMENT_REVIEW on any version mismatch, DUPLICATE or CONFLICT_REVIEW
     * against an existing round result, otherwise ACCEPTED or DIFFERENCE_REVIEW.
     *
     * <p>State impact: the observation row plus its receipt are appended, the upload scope is marked
     * submitted, an EXPIRED event discards its photos and stores empty facts instead, a terminal task
     * appends late evidence, CONFLICT_REVIEW and DIFFERENCE_REVIEW open an ASSET_ADMIN todo, a counted
     * outcome appends a round result and raises the item result_count, and a non-terminal counted
     * event raises the task captured_result_count and version. The task event INVENTORY_OBSERVED is
     * always written.
     *
     * @param actor caller whose session is revalidated under the task lock
     * @param taskId inventory task the observation belongs to
     * @param input client event id, raw and calibrated times, device, optional item versions and the
     *     observed facts with their photo ids
     * @return receipt of this event: outcome, counted flag, difference dimensions, server reception
     *     time and whether recollection is required
     * @throws InventoryFailure 404 INVENTORY_TASK_NOT_FOUND or INVENTORY_ITEM_NOT_FOUND, 403
     *     INVENTORY_PARTICIPATION_REQUIRED / INVENTORY_PARTICIPATION_REVOKED /
     *     INVENTORY_PERSON_OUTSIDE_TASK / INVENTORY_PHOTO_NOT_AUTHORIZED, 409 INVENTORY_EVENT_CONFLICT
     *     for a replayed event id with a different actor, binding or payload, 409
     *     INVENTORY_NOT_COLLECTING while the task is DRAFT, READY or DELETED, or 400 for
     *     INVENTORY_TIME_INVALID, INVENTORY_FACT_INVALID, INVENTORY_MANUAL_REASON_REQUIRED,
     *     INVENTORY_CUSTODY_INVALID, INVENTORY_IDENTIFIER_INVALID, INVENTORY_PHOTO_REQUIRED,
     *     INVENTORY_FINDING_DESCRIPTION_REQUIRED, INVENTORY_UNKNOWN_REASON_REQUIRED and
     *     INVENTORY_PHOTO_DUPLICATE
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ, rollbackFor = Exception.class)
    public SealViews.ObservationReceipt submit(
            RequisitionActorContext.Actor actor,
            long taskId,
            InventoryObservationInput.Observation input) {
        var current = actors.revalidateLocked(actor);
        Long binding = identities.bindingId(actor);
        // Revalidate ownership before reading even an existing receipt.
        var task = task(current, taskId);
        if (!tasks.activeParticipant(taskId, current.id())) {
            throw new InventoryFailure(403, "INVENTORY_PARTICIPATION_REQUIRED");
        }
        String payload = sha(json.writeValueAsString(input));
        var replay = replay(taskId, input.eventId().toString(), payload, current, binding);
        if (replay != null) {
            return replay;
        }
        Instant received = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        requireTime(input.rawObservedAt());
        if (input.rawScannedAt() != null) {
            requireTime(input.rawScannedAt());
        }
        requireTime(input.firstPersistedAt());
        requireTime(input.expiresAt());
        var time = time(current.id(), binding, input, received);
        validateFacts(taskId, current, binding, input, !"EXPIRED".equals(time.decision()));
        Item item = input.itemId() == null ? null : tasks.lockedItem(taskId, input.itemId());
        String status = task.taskStatus();
        if (List.of("DRAFT", "READY", "DELETED").contains(status)) {
            throw new InventoryFailure(409, "INVENTORY_NOT_COLLECTING");
        }
        var classification = observationReceipt(input, status, time, item, current, received);
        var submission = new Submission(current, binding, received, payload, time);
        storeObservation(input, classification, submission, task);
        Long observation = observations.observationId(taskId, input.eventId().toString());
        applyObservation(task, observation, received, input, classification);
        auditObservation(current, received, actor, task, classification);
        LOG.info("Inventory observation submitted for task {} by actor {}.", taskId, actor.id());
        return classification.receipt();
    }

    private record Classification(SealViews.ObservationReceipt receipt, String fact, boolean terminal, String outcome) { }

    private Classification observationReceipt(InventoryObservationInput.Observation input, String status,
            InventoryObservationTime.Result time, InventoryTaskRepository.Item item,
            RequisitionActorContext.Current current, Instant received) {
        String outcome;
        var differences = new java.util.ArrayList<String>();
        String fact = sha(json.writeValueAsString(input.actual()));
        boolean terminal = List.of("COMPLETED", "CANCELLED", "TERMINATED").contains(status);
        if ("TIME_REVIEW".equals(time.decision())) {
            outcome = "TIME_REVIEW";
        } else if ("EXPIRED".equals(time.decision())) {
            outcome = "EXPIRED";
        } else if (terminal) {
            outcome = "LATE_REVIEW";
        } else if (item == null) {
            outcome = "FINDING_REVIEW";
        } else if (!Objects.equals(item.executorAccountId(), current.id())
                || item.assignmentVersion() != input.assignmentVersion()
                || item.recheckGeneration() != input.recheckGeneration()
                || !Objects.equals(item.assetVersion(), input.assetVersion())) {
            outcome = "OLD_ASSIGNMENT_REVIEW";
        } else {
            String existing = observations.roundFactHash(input.itemId(), input.recheckGeneration());
            if (existing != null) {
                outcome = fact.equals(existing) ? "DUPLICATE" : "CONFLICT_REVIEW";
            } else {
                differences = differences(item, input);
                outcome = differences.isEmpty() ? "ACCEPTED" : "DIFFERENCE_REVIEW";
            }
        }
        var receipt =
                new SealViews.ObservationReceipt(
                        input.eventId().toString(),
                        outcome,
                        List.of("ACCEPTED", "DIFFERENCE_REVIEW").contains(outcome),
                        differences,
                        received.toString(),
                        "EXPIRED".equals(outcome));
        return new Classification(receipt, fact, terminal, outcome);
    }

    private record Submission(RequisitionActorContext.Current current, Long binding, Instant received,
            String payload, InventoryObservationTime.Result time) { }

    private void storeObservation(InventoryObservationInput.Observation input, Classification classification,
            Submission submission, InventoryTaskRepository.Task task) {
        // Expiry retains only minimal refusal metadata, never a new late-evidence body.
        String facts = "EXPIRED".equals(classification.outcome()) ? "{}" : json.writeValueAsString(input);
        if ("EXPIRED".equals(classification.outcome())) {
            var scope = observations.uploadScope(task.id(), input.eventId().toString(), false);
            var evidence = attachments.getIfAvailable();
            if (evidence != null && scope != null) {
                evidence.discard("INVENTORY_EVENT", scope.id(), "EVENT_EXPIRED");
                db.update("UPDATE fams_inventory_upload_scope SET discarded_at=? WHERE id=?",
                        timestamp(submission.received()), scope.id());
            }
        }
        db.update(
                "INSERT INTO"
                    + " fams_inventory_observation(task_id,client_event_id,actor_account_id,binding_id,device_id,"
                    + "item_id,assignment_version,recheck_generation,snapshot_asset_version,source,asset_code,"
                    + "raw_observed_at,first_persisted_at,client_expires_at,calibrated_observed_at,"
                    + "calibrated_persisted_at,calibration_id,received_at,facts_json,payload_sha256,fact_sha256,"
                    + "outcome,receipt_json)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                task.id(),
                input.eventId().toString(),
                submission.current().id(),
                submission.binding(),
                input.deviceId().toString(),
                input.itemId(),
                input.assignmentVersion(),
                input.recheckGeneration(),
                input.assetVersion(),
                input.source(),
                "EXPIRED".equals(classification.outcome()) ? null : input.assetCode(),
                timestamp(input.rawObservedAt()),
                timestamp(input.firstPersistedAt()),
                timestamp(input.expiresAt()),
                timestamp(submission.time().observedAt()),
                timestamp(submission.time().persistedAt()),
                input.calibrationId() == null ? null : input.calibrationId().toString(),
                timestamp(submission.received()),
                facts,
                submission.payload(),
                classification.fact(),
                classification.outcome(),
                json.writeValueAsString(classification.receipt()));
        db.update(
                "UPDATE fams_inventory_upload_scope SET submitted_at=? WHERE task_id=? AND"
                    + " client_event_id=?",
                timestamp(submission.received()),
                task.id(),
                input.eventId().toString());
    }

    private void applyObservation(InventoryTaskRepository.Task task, Long observation, Instant received,
            InventoryObservationInput.Observation input, Classification classification) {
        if (classification.terminal() && !"EXPIRED".equals(classification.outcome())) {
            late.append(
                    new InventoryLateEvidencePort.Task(task.id(), task.taskStatus(), task.version()),
                    java.util.Objects.requireNonNull(observation));
        }
        if ("CONFLICT_REVIEW".equals(classification.outcome()) || "DIFFERENCE_REVIEW".equals(classification.outcome())) {
            db.update("""
                    INSERT INTO fams_todo
                        (pool_type,business_type,business_id,todo_type,todo_status,opened_at)
                    VALUES ('ASSET_ADMIN','INVENTORY_OBSERVATION',?,?,'OPEN',?)
                    """, observation, classification.outcome().equals("CONFLICT_REVIEW") ? "INVENTORY_CONFLICT" : "INVENTORY_DIFFERENCE",
                    timestamp(received));
        }
        if (classification.receipt().counted()) {
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_round_result(item_id,recheck_generation,observation_id,fact_sha256)"
                        + " VALUES (?,?,?,?)",
                    input.itemId(),
                    input.recheckGeneration(),
                    observation,
                    classification.fact());
            db.update(
                    "UPDATE fams_inventory_item SET result_count=result_count+1 WHERE id=?",
                    input.itemId());
        }
        if (!classification.terminal() && !"EXPIRED".equals(classification.outcome())) {
            db.update(
                    "UPDATE fams_inventory_task SET"
                        + " captured_result_count=captured_result_count+1,version=version+1,updated_at=?"
                        + " WHERE id=?",
                    timestamp(received),
                    task.id());
        }
    }

    private void auditObservation(RequisitionActorContext.Current current, Instant received,
            RequisitionActorContext.Actor actor, InventoryTaskRepository.Task task, Classification classification) {
        db.update(
                "INSERT INTO"
                    + " fams_inventory_task_event(task_id,actor_account_id,action,detail_json,occurred_at)"
                    + " VALUES (?,?,'INVENTORY_OBSERVED',?,?)",
                task.id(),
                current.id(),
                json.writeValueAsString(classification.receipt()),
                timestamp(received));
        db.update(
                "INSERT INTO"
                    + " fams_audit_event(request_id,actor_account_id,actor_role,action,resource_type,resource_id,"
                    + "before_version,after_version,occurred_at,detail_json)"
                    + " VALUES (?,?,?,'INVENTORY_OBSERVED','INVENTORY_TASK',?,?,?,?,?)",
                actor.requestId().toString(),
                current.id(),
                current.roles().stream().map(Enum::name).sorted().findFirst().orElseThrow(),
                task.id(),
                task.version(),
                task.version() + (!classification.terminal() && !"EXPIRED".equals(classification.outcome()) ? 1 : 0),
                timestamp(received),
                json.writeValueAsString(classification.receipt()));
    }

    private Task task(RequisitionActorContext.Current current, long id) {
        var task = tasks.task(id, true);
        var participant = tasks.participant(id, current.id());
        if (participant != null && participant.revokedAt() != null) {
            throw new InventoryFailure(403, "INVENTORY_PARTICIPATION_REVOKED");
        }
        if (!current.has(Role.ASSET_ADMIN) && participant == null) {
            throw new InventoryFailure(403, "INVENTORY_PARTICIPATION_REQUIRED");
        }
        return task;
    }

    private SealViews.ObservationReceipt replay(long taskId, String clientEventId, String payload,
            RequisitionActorContext.Current current, Long binding) {
        var row = observations.receipt(taskId, clientEventId);
        if (row == null) {
            return null;
        }
        if (row.actorAccountId() != current.id() || !Objects.equals(row.bindingId(), binding)
                || !payload.equals(row.payloadSha256())) {
            throw new InventoryFailure(409, "INVENTORY_EVENT_CONFLICT");
        }
        return json.readValue(row.receiptJson(), SealViews.ObservationReceipt.class);
    }

    private InventoryObservationTime.Result time(
            long actor, Long binding, InventoryObservationInput.Observation input, Instant now) {
        if (input.calibrationId() == null) {
            return InventoryObservationTime.evaluate(input, null, null, now);
        }
        var row = observations.calibration(input.calibrationId().toString());
        if (row == null) {
            throw new InventoryFailure(400, "INVENTORY_CALIBRATION_INVALID");
        }
        if (row.actorAccountId() != actor || !Objects.equals(binding, row.bindingId())
                || !input.deviceId().toString().equals(row.deviceId())) {
            throw new InventoryFailure(403, "INVENTORY_CALIBRATION_IDENTITY");
        }
        return InventoryObservationTime.evaluate(
                input, row.clientTime().toInstant(ZoneOffset.UTC), row.serverTime().toInstant(ZoneOffset.UTC), now);
    }

    private void validateFacts(
            long task,
            RequisitionActorContext.Current actor,
            Long binding,
            InventoryObservationInput.Observation input,
            boolean inspectPhotos) {
        validateSourceAndCustody(input);
        validateObservationIdentifiers(input);
        requireFindingEvidence(input);
        if (input.actual().responsibleEmployeeId() != null
                && !observations.containsResponsibleEmployee(task, input.actual().responsibleEmployeeId().toString())) {
            throw new InventoryFailure(403, "INVENTORY_PERSON_OUTSIDE_TASK");
        }
        requireCompleteFacts(input);
        verifyPhotoScope(task, input, inspectPhotos, actor, binding);
    }

    private static void validateSourceAndCustody(InventoryObservationInput.Observation input) {
        if (!List.of("SCAN", "CODE", "MANUAL").contains(input.source())
                || !List.of("GOOD", "DAMAGED", "UNKNOWN").contains(input.actual().condition())) {
            throw new InventoryFailure(400, "INVENTORY_FACT_INVALID");
        }
        if (!"SCAN".equals(input.source())
                && (input.manualReason() == null || input.manualReason().isBlank())) {
            throw new InventoryFailure(400, "INVENTORY_MANUAL_REASON_REQUIRED");
        }
        if (input.actual().custodyType() != null
                && !List.of("STORAGE", "PERSONAL", "SHARED")
                        .contains(input.actual().custodyType())) {
            throw new InventoryFailure(400, "INVENTORY_CUSTODY_INVALID");
        }
    }

    private static void validateObservationIdentifiers(InventoryObservationInput.Observation input) {
        if (input.itemId() != null && input.itemId() <= 0
                || input.actual().locationId() != null && input.actual().locationId() <= 0
                || input.actual().responsibleEmployeeId() != null
                        && input.actual().responsibleEmployeeId() <= 0
                || input.assetVersion() != null && input.assetVersion() < 0) {
            throw new InventoryFailure(400, "INVENTORY_IDENTIFIER_INVALID");
        }
    }

    private static void requireFindingEvidence(InventoryObservationInput.Observation input) {
        if ((input.itemId() == null || "DAMAGED".equals(input.actual().condition()))
                && input.photoIds().isEmpty()) {
            throw new InventoryFailure(400, "INVENTORY_PHOTO_REQUIRED");
        }
        if (input.itemId() == null
                && (input.actual().description() == null
                        || input.actual().description().isBlank())) {
            throw new InventoryFailure(400, "INVENTORY_FINDING_DESCRIPTION_REQUIRED");
        }
    }

    private static void requireCompleteFacts(InventoryObservationInput.Observation input) {
        var actual = input.actual();
        boolean custodianMissing = !"STORAGE".equals(actual.custodyType()) && actual.responsibleEmployeeId() == null;
        boolean incomplete = actual.locationId() == null || actual.custodyType() == null
                || custodianMissing || "UNKNOWN".equals(actual.condition());
        if (incomplete && (actual.unknownReason() == null || actual.unknownReason().isBlank())) {
            throw new InventoryFailure(400, "INVENTORY_UNKNOWN_REASON_REQUIRED");
        }
        if (input.photoIds().stream().distinct().count() != input.photoIds().size()) {
            throw new InventoryFailure(400, "INVENTORY_PHOTO_DUPLICATE");
        }
    }

    private void verifyPhotoScope(long task, InventoryObservationInput.Observation input,
            boolean inspectPhotos, RequisitionActorContext.Current actor, Long binding) {
        // Expiry skips reading disposed bytes, never authorization to dispose another scope.
        var scope = observations.uploadScope(task, input.eventId().toString(), false);
        if (scope == null) {
            if (inspectPhotos && !input.photoIds().isEmpty()) {
                throw new InventoryFailure(403, "INVENTORY_PHOTO_NOT_AUTHORIZED");
            }
            return;
        }
        if (scope.actorAccountId() != actor.id()
                || !Objects.equals(scope.bindingId(), binding)
                || !input.deviceId().toString().equals(scope.deviceId())) {
            throw new InventoryFailure(403, "INVENTORY_PHOTO_NOT_AUTHORIZED");
        }
        if (inspectPhotos) {
            var evidence = attachments.getIfAvailable();
            if (evidence == null) {
                throw new InventoryFailure(403, "INVENTORY_PHOTO_NOT_AUTHORIZED");
            }
            for (UUID photo : input.photoIds()) {
                if (!evidence.clean(
                        "INVENTORY_EVENT", scope.id(), actor.id(), photo)) {
                    throw new InventoryFailure(403, "INVENTORY_PHOTO_NOT_AUTHORIZED");
                }
            }
        }
    }

    private java.util.ArrayList<String> differences(
            Item item, InventoryObservationInput.Observation input) {
        var result = new java.util.ArrayList<String>();
        var snapshot = json.readTree(item.snapshotJson());
        if (!Objects.equals(
                snapshot.path("locationId").asText(null),
                input.actual().locationId() == null
                        ? null
                        : input.actual().locationId().toString())) {
            result.add("LOCATION");
        }
        if (!Objects.equals(
                snapshot.path("custodyType").asText(null), input.actual().custodyType())) {
            result.add("USAGE_MODE");
        }
        String person = snapshot.path("responsibleEmployeeId").asText(null);
        if (person == null) {
            person = snapshot.path("departmentResponsibleEmployeeId").asText(null);
        }
        if (!Objects.equals(
                        person,
                        input.actual().responsibleEmployeeId() == null
                                ? null
                                : input.actual().responsibleEmployeeId().toString())
                || input.actual().responsibilityHint() != null
                        && !input.actual().responsibilityHint().isBlank()) {
            result.add("RESPONSIBILITY");
        }
        if (!"GOOD".equals(input.actual().condition())) {
            result.add("CONDITION");
        }
        if (input.actual().unknownReason() != null && !input.actual().unknownReason().isBlank()) {
            result.add("UNKNOWN");
        }
        String current = assets.currentSnapshot(item.assetId());
        if (current == null) {
            result.add("PERIOD_MOVEMENT");
        } else {
            var latest = json.readTree(current);
            for (String field :
                    List.of(
                            "locationId",
                            "custodyType",
                            "responsibleEmployeeId",
                            "departmentResponsibleEmployeeId",
                            "usingOrganizationId",
                            "lifecycle",
                            "exception",
                            "warehouseId")) {
                if (!Objects.equals(snapshot.path(field), latest.path(field))) {
                    result.add("PERIOD_MOVEMENT");
                    break;
                }
            }
        }
        return result;
    }

    private void requireTime(Instant time) {
        if (time.isBefore(Instant.parse("2000-01-01T00:00:00Z"))
                || time.isAfter(Instant.parse("2100-01-01T00:00:00Z"))
                || !time.equals(time.truncatedTo(java.time.temporal.ChronoUnit.MILLIS))) {
            throw new InventoryFailure(400, "INVENTORY_TIME_INVALID");
        }
    }

    private Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private String sha(String value) {
        return StoredFingerprint.hash(value);
    }
}
