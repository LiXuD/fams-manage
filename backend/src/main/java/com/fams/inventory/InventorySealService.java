package com.fams.inventory;

import static com.fams.inventory.InventoryFingerprint.hash;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.asset.AssetInventorySealPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;

import com.fams.inventory.InventoryNormalReviewRepository.Observation;
import com.fams.inventory.InventorySealSnapshots.ReviewedItem;
import com.fams.inventory.InventoryTaskRepository.Item;
import com.fams.inventory.InventoryTaskRepository.Task;
import com.fams.loss.InventoryLossPort;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Task lock freezes reports, accepted dates and original receipts in one transaction. */
@Service
@Profile("fams-product")
public class InventorySealService {
    private static final Logger LOG = LoggerFactory.getLogger(InventorySealService.class);
    private static final int ASSET_BATCH_SIZE = 200;
    private static final int MIN_WAIVER_LENGTH = 10;

    private record Evaluation(
            List<ReviewedItem> items,
            Map<Long, AssetInventoryReviewPort.Context> contexts,
            List<Observation> observations,
            List<SealViews.SyncParticipant> synchronization,
            Map<Long, InventoryLossPort.Progress> lossProgress,
            String synchronizationDigest,
            List<SealViews.Blocker> blockers) {}

    private final JdbcTemplate db;
    private final InventorySealRepository sealed;
    private final InventorySealSourceRepository sources;
    private final InventoryTaskRepository tasks;
    private final ObjectMapper json;
    private final RequisitionActorContext actors;
    private final AssetInventoryReviewPort assets;
    private final AssetInventorySealPort dates;
    private final InventorySealEvidence evidence;
    private final InventorySealSnapshots snapshots;
    private final InventorySynchronizationService synchronization;
    private final Clock clock;
    private final InventoryLossPort losses;

    public InventorySealService(
            JdbcTemplate db,
            InventorySealRepository sealed,
            InventorySealSourceRepository sources,
            InventoryTaskRepository tasks,
            ObjectMapper json,
            RequisitionActorContext actors,
            AssetInventoryReviewPort assets,
            AssetInventorySealPort dates,
            InventorySealEvidence evidence,
            InventorySynchronizationService synchronization,
            Clock clock, InventoryLossPort losses) {
        this.db = db;
        this.sealed = sealed;
        this.sources = sources;
        this.tasks = tasks;
        this.json = json;
        this.actors = actors;
        this.assets = assets;
        this.dates = dates;
        this.evidence = evidence;
        this.snapshots = new InventorySealSnapshots(sources, json);
        this.synchronization = synchronization;
        this.clock = clock;
        this.losses = losses;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SealViews.Preflight preflight(Actor actor, long taskId) {
        InventoryReviewAccess.requireAdmin(actors, actor);
        var task = sources.task(taskId);
        if ("COMPLETED".equals(task.taskStatus())) {
            return new SealViews.Preflight(
                    SealViews.taskRow(json, task),
                    true,
                    report(actor, taskId),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        var evaluation = evaluate(actor, task);
        long missing =
                evaluation.synchronization().stream().filter(row -> !row.current()).count();
        LOG.debug("Seal preflight requested for task {} by actor {}.", taskId, actor.id());
        return new SealViews.Preflight(
                SealViews.taskRow(json, task),
                false,
                null,
                evaluation.blockers().stream().limit(200).toList(),
                evaluation.blockers().size(),
                evaluation.synchronization(),
                evaluation.synchronizationDigest(),
                missing,
                true,
                evaluation.blockers().isEmpty() && missing == 0);
    }

    @Transactional(
        isolation = Isolation.REPEATABLE_READ,
        rollbackFor = Exception.class,
        noRollbackFor = InventoryReviewConflict.class)
    public SealViews.SealReceipt seal(
            Actor actor, long taskId, long version, UUID key, InventorySealInput input) {
        var current = InventoryReviewAccess.requireAdmin(actors, actor);
        var task = sources.task(taskId);
        String payload = hash(version + "\n" + json.writeValueAsString(input));
        var replay = replay(actor, current, task, key, payload, SealViews.SealReceipt.class);
        if (replay != null) {
            return replay;
        }
        if (task.version() != version
                || !"WAITING_REVIEW".equals(task.taskStatus())) {
            conflict(actor, current, task, "INVENTORY_SEAL_TASK_CHANGED");
        }
        if (input.reason().strip().length() < 3) {
            throw new InventoryFailure(400, "INVENTORY_SEAL_REASON_REQUIRED");
        }
        var evaluation = evaluate(actor, task);
        if (!evaluation.blockers().isEmpty()) {
            throw new InventoryFailure(409, evaluation.blockers().getFirst().code());
        }
        if (!evaluation.synchronizationDigest().equals(input.synchronizationDigest())) {
            conflict(actor, current, task, "INVENTORY_SEAL_SYNCHRONIZATION_CHANGED");
        }
        long missing =
                evaluation.synchronization().stream().filter(row -> !row.current()).count();
        String waiver = synchronizationWaiver(missing, input.missingSynchronizationReason());
        var zone = ZoneId.of(task.timezoneId());
        var accepted = evaluation.items().stream()
                .filter(row -> "ACCEPTED".equals(row.review().reviewStatus()))
                .map(row -> new AssetInventorySealPort.AcceptedObservation(
                        row.item().assetId(), row.review().observationId(), instant(row.review().verifiedObservedAt())))
                .toList();
        var changes = advanceDates(accepted, zone);
        var itemTexts = snapshots.items(evaluation.items(), evaluation.contexts(), evaluation.lossProgress(), changes);
        var evidenceTexts = snapshots.evidence(evaluation.observations());
        var now = now();
        var metadata = new SealMetadata(current, zone, accepted.size(), input.reason().strip(), waiver, now.toInstant());
        var report = new FrozenReport(
                header(task, metadata, evaluation.synchronizationDigest()),
                itemTexts, evidenceTexts, evaluation.synchronization().stream().map(json::writeValueAsString).toList());
        String checksum = report.checksum();
        persistReport(task, metadata, evaluation, report, checksum);
        db.update(
                "UPDATE fams_inventory_task SET"
                        + " task_status='COMPLETED',version=version+1,updated_at=? WHERE id=?",
                now,
                taskId);
        var response =
                new SealViews.SealReceipt(
                        Long.toString(taskId),
                        version + 1,
                        "COMPLETED",
                        checksum,
                        accepted.size(),
                        evaluation.items().size() - accepted.size(),
                        missing);
        audit(actor, current, task, "INVENTORY_SEALED", version + 1, response);
        db.update(
                "INSERT INTO"
                    + " fams_inventory_review_receipt(task_id,actor_account_id,operation,request_id,payload_sha256,"
                    + "response_json,created_at)"
                    + " VALUES (?,?,'SEAL',?,?,?,?)",
                taskId,
                current.id(),
                key.toString(),
                payload,
                json.writeValueAsString(response),
                now);
        LOG.info("Inventory task sealed for task {} by actor {}.", taskId, actor.id());
        return response;
    }

    private static String synchronizationWaiver(long missing, String reason) {
        String waiver = reason == null ? "" : reason.strip();
        if (missing > 0 && waiver.length() < MIN_WAIVER_LENGTH) {
            throw new InventoryFailure(409, "INVENTORY_SEAL_SYNCHRONIZATION_REQUIRED");
        }
        if (missing == 0 && !waiver.isEmpty()) {
            throw new InventoryFailure(400, "INVENTORY_SEAL_UNNECESSARY_WAIVER");
        }
        return waiver;
    }

    private Map<Long, AssetInventorySealPort.DateChange> advanceDates(
            List<AssetInventorySealPort.AcceptedObservation> accepted, ZoneId zone) {
        var changes = new LinkedHashMap<Long, AssetInventorySealPort.DateChange>();
        for (int offset = 0; offset < accepted.size(); offset += ASSET_BATCH_SIZE) {
            for (var change :
                    dates.advance(
                            accepted.subList(offset, Math.min(offset + ASSET_BATCH_SIZE, accepted.size())),
                            zone)) {
                changes.put(change.assetId(), change);
            }
        }
        return changes;
    }

    private record SealMetadata(Current actor, ZoneId zone, int acceptedCount, String reason, String waiver,
            Instant sealedAt) { }

    private String header(Task task, SealMetadata metadata, String syncDigest) {
        ObjectNode frozenTask = json.valueToTree(FindingViews.task(task, snapshots.snapshotJson(task.rangeJson())));
        frozenTask.put("task_status", "COMPLETED");
        frozenTask.put("version", task.version() + 1);
        return json.writeValueAsString(Map.of(
                "task", frozenTask,
                "sealedAt", metadata.sealedAt().toString(),
                "processedBy", metadata.actor().username(),
                "processedByAccountId", Long.toString(metadata.actor().id()),
                "reason", metadata.reason(),
                "missingSynchronizationReason", metadata.waiver(),
                "synchronizationDigest", syncDigest,
                "declarationOnly", true));
    }

    private record FrozenReport(String header, List<String> items, List<String> evidence, List<String> synchronization) {
        String checksum() {
            return hash(header + "\n" + String.join("\n", items) + "\n" + String.join("\n", evidence)
                    + "\n" + String.join("\n", synchronization));
        }
    }

    private void persistReport(Task task, SealMetadata metadata, Evaluation evaluation,
            FrozenReport report, String checksum) {
        var itemTexts = report.items();
        var evidenceTexts = report.evidence();
        var syncTexts = report.synchronization();
        db.update("""
                INSERT INTO fams_inventory_sealed_report
                    (task_id,task_version,timezone_id,expected_count,accepted_count,not_observed_count,captured_count,
                     actor_account_id,actor_username,seal_reason,missing_sync_reason,sync_digest,report_sha256,
                     snapshot_json,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, task.id(), task.version() + 1, metadata.zone().getId(), task.expectedCount(), metadata.acceptedCount(),
                evaluation.items().size() - metadata.acceptedCount(), task.capturedResultCount(), metadata.actor().id(),
                metadata.actor().username(), metadata.reason(), metadata.waiver().isEmpty() ? null : metadata.waiver(),
                evaluation.synchronizationDigest(), checksum, report.header(), Timestamp.from(metadata.sealedAt()));
        for (int index = 0; index < itemTexts.size(); index++) {
            var item = evaluation.items().get(index).item();
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_sealed_item(task_id,item_id,asset_id,recheck_generation,snapshot_json,"
                        + "snapshot_sha256)"
                        + " VALUES (?,?,?,?,?,?)",
                    task.id(),
                    item.id(),
                    item.assetId(),
                    item.recheckGeneration(),
                    itemTexts.get(index),
                    hash(itemTexts.get(index)));
        }
        for (int index = 0; index < evidenceTexts.size(); index++) {
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_sealed_evidence(task_id,observation_id,snapshot_json,snapshot_sha256)"
                        + " VALUES (?,?,?,?)",
                    task.id(),
                    evaluation.observations().get(index).id(),
                    evidenceTexts.get(index),
                    hash(evidenceTexts.get(index)));
        }
        for (int index = 0; index < syncTexts.size(); index++) {
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_sealed_sync(task_id,account_id,snapshot_json,snapshot_sha256)"
                        + " VALUES (?,?,?,?)",
                    task.id(),
                    evaluation.synchronization().get(index).accountId(),
                    syncTexts.get(index),
                    hash(syncTexts.get(index)));
        }
    }

    /** Replays the original seal response with the same task lock and payload digest. */
    private <T> T replay(Actor actor, Current current, Task task, UUID key, String payload, Class<T> type) {
        var receipt = sources.receipt(task.id(), current.id(), key);
        if (receipt == null) {
            return null;
        }
        if (!payload.equals(receipt.payloadSha256())) {
            conflict(actor, current, task, "INVENTORY_SEAL_IDEMPOTENCY_CONFLICT");
        }
        return json.readValue(receipt.responseJson(), type);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SealViews.SealedReportRow report(Actor actor, long taskId) {
        InventoryReviewAccess.requireAdmin(actors, actor);
        tasks.lockedReviewTask(taskId);
        var report = sealed.report(taskId);
        if (report == null) {
            throw new InventoryFailure(404, "INVENTORY_SEALED_REPORT_NOT_FOUND");
        }
        LOG.debug("Sealed report row requested for task {}.", taskId);
        return SealViews.sealedReportRow(json, report);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SealViews.Page<SealViews.SnapshotRow> reportRows(
            Actor actor, long taskId, String section, int page, int size) {
        report(actor, taskId);
        var reportSection = switch (section) {
            case "items" -> InventorySealRepository.Section.ITEMS;
            case "evidence" -> InventorySealRepository.Section.EVIDENCE;
            case "synchronization" -> InventorySealRepository.Section.SYNCHRONIZATION;
            default -> throw new InventoryFailure(400, "INVENTORY_REPORT_SECTION_INVALID");
        };
        var rows = sealed.snapshots(taskId, reportSection, size, (page - 1) * size);
        LOG.debug("Sealed report rows requested for task {} section {} page {} size {}.", taskId, section, page, size);
        return new SealViews.Page<>(
                rows.stream().map(row -> SealViews.snapshotRow(json, row)).toList(),
                sealed.snapshotCount(taskId, reportSection), page, size);
    }

    private Evaluation evaluate(Actor actor, Task task) {
        var blockers = new ArrayList<SealViews.Blocker>();
        if (!"WAITING_REVIEW".equals(task.taskStatus())) {
            blockers.add(new SealViews.Blocker("INVENTORY_SEAL_WAITING_REVIEW_REQUIRED", null, null));
        }
        var missingReasons = sources.missingReasonIds(task.id());
        var lossProgress = losses.progress(missingReasons);
        if (missingReasons.stream().anyMatch(id -> {
            var report = lossProgress.get(id);
            return report == null || !report.transferred();
        })) {
            blockers.add(new SealViews.Blocker("INVENTORY_SEAL_PHYSICAL_MISSING_OPEN", null, null));
        }
        var items = sources.items(task.id());
        if (items.isEmpty() || items.size() != task.expectedCount()) {
            blockers.add(new SealViews.Blocker("INVENTORY_SEAL_FROZEN_RANGE_MISMATCH", null, null));
        }
        var contexts = new LinkedHashMap<Long, AssetInventoryReviewPort.Context>();
        for (int offset = 0; offset < items.size(); offset += ASSET_BATCH_SIZE) {
            var ids = items.subList(offset, Math.min(offset + ASSET_BATCH_SIZE, items.size())).stream()
                    .map(Item::assetId)
                    .toList();
            if (dates.lock(ids)) {
                contexts.putAll(assets.contexts(ids, instant(task.publishedAt())));
            } else {
                blockers.add(new SealViews.Blocker("INVENTORY_SEAL_ASSET_UNAVAILABLE", null, null));
            }
        }
        var reviewedItems = new ArrayList<ReviewedItem>();
        for (var item : items) {
            var review = sources.review(item.id(), item.recheckGeneration());
            reviewedItems.add(new ReviewedItem(item, review));
            try {
                evidence.validate(task, item, review, contexts.get(item.assetId()));
            } catch (InventoryFailure failure) {
                blockers.add(new SealViews.Blocker(failure.getMessage(), Long.toString(item.id()), null));
            }
        }
        var observations = sources.observations(task.id());
        for (var row : observations) {
            try {
                evidence.subjects(task, row.id(), new InventoryDifferenceService.DimensionEvidence(
                        row.itemId(), row.recheckGeneration(), row.outcome(), row.receiptJson(), row.factsJson()));
            } catch (InventoryFailure failure) {
                blockers.add(new SealViews.Blocker(failure.getMessage(), null, Long.toString(row.id())));
            }
        }
        var roster = new ArrayList<SealViews.SyncParticipant>();
        int page = 1;
        while (true) {
            var result = synchronization.status(actor, task.id(), page++, 100);
            roster.addAll(result.items());
            if (roster.size() >= result.total()) {
                break;
            }
            if (result.items().isEmpty()) {
                throw new IllegalStateException("Inventory synchronization page incomplete");
            }
        }
        return new Evaluation(reviewedItems, contexts, observations, roster, lossProgress,
                hash(json.writeValueAsString(roster)), blockers);
    }

    private void conflict(Actor actor, Current current, Task task, String code) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("taskVersion", Long.toString(task.version()));
        fields.put("result", task.taskStatus());
        fields.put("readOnlyUrl", InventoryReviewLinks.task(actor, task.id()));
        var processor = sealed.processor(task.id());
        if (processor != null) {
            fields.put("processedBy", processor.actorUsername());
            fields.put("processedAt", instant(processor.createdAt()).toString());
            fields.put("method", "SEAL");
        }
        audit(
                actor,
                current,
                task,
                "INVENTORY_SEAL_CONFLICT_REJECTED",
                task.version(),
                Map.of("code", code, "fields", fields));
        throw new InventoryReviewConflict(code, fields);
    }

    private void audit(
            Actor actor,
            Current current,
            Task task,
            String action,
            long after,
            Object detail) {
        String value = json.writeValueAsString(detail);
        var time = now();
        db.update(
                "INSERT INTO"
                    + " fams_inventory_task_event(task_id,actor_account_id,action,detail_json,occurred_at)"
                    + " VALUES (?,?,?,?,?)",
                task.id(),
                current.id(),
                action,
                value,
                time);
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
                after,
                time,
                value);
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
    }

    private Instant instant(Object value) {
        return value instanceof Timestamp time
                ? time.toInstant()
                : ((java.time.LocalDateTime) value).toInstant(java.time.ZoneOffset.UTC);
    }
}
