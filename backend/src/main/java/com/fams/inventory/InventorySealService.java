package com.fams.inventory;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.asset.AssetInventorySealPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;

import com.fams.inventory.InventoryNormalReviewRepository.Observation;
import com.fams.inventory.InventorySelectionRepository.Review;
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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Task lock freezes reports, accepted dates and original receipts in one transaction. */
@Service
@Profile("fams-product")
public class InventorySealService {
    private static final Logger LOG = LoggerFactory.getLogger(InventorySealService.class);
    private record ReviewedItem(Item item, Review review) {}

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
        this.synchronization = synchronization;
        this.clock = clock;
        this.losses = losses;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SealViews.Preflight preflight(Actor actor, long taskId) {
        admin(actor);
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
        var current = admin(actor);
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
        String waiver =
                input.missingSynchronizationReason() == null
                        ? ""
                        : input.missingSynchronizationReason().strip();
        if (missing > 0 && waiver.length() < 10) {
            throw new InventoryFailure(409, "INVENTORY_SEAL_SYNCHRONIZATION_REQUIRED");
        }
        if (missing == 0 && !waiver.isEmpty()) {
            throw new InventoryFailure(400, "INVENTORY_SEAL_UNNECESSARY_WAIVER");
        }
        ZoneId zone = ZoneId.of(task.timezoneId());
        var changes = new LinkedHashMap<Long, AssetInventorySealPort.DateChange>();
        var accepted = evaluation.items().stream()
                .filter(row -> "ACCEPTED".equals(row.review().reviewStatus()))
                .map(row -> new AssetInventorySealPort.AcceptedObservation(
                        row.item().assetId(),
                        row.review().observationId(),
                        instant(row.review().verifiedObservedAt())))
                .toList();
        for (int offset = 0; offset < accepted.size(); offset += 200) {
            for (var change :
                    dates.advance(
                            accepted.subList(offset, Math.min(offset + 200, accepted.size())),
                            zone)) {
                changes.put(change.assetId(), change);
            }
        }
        var frozenItems = new ArrayList<Map<String, Object>>();
        for (var reviewed : evaluation.items()) {
            var item = reviewed.item();
            var packet = new LinkedHashMap<String, Object>();
            packet.put("item", FindingViews.item(item, snapshotJson(item.snapshotJson())));
            ObjectNode reviewSnapshot = json.valueToTree(FindingViews.normalReviewState(reviewed.review()));
            reviewSnapshot.put("asset_id", Long.toString(item.assetId()));
            packet.put("review", reviewSnapshot);
            packet.put("current",
                    json.readValue(evaluation.contexts().get(item.assetId()).snapshotJson(), Object.class));
            packet.put("selectionHistory", sources.selectionHistory(item.id()).stream().map(this::selectionSnapshot).toList());
            var unobservedHistory = sources.reasonHistory(item.id());
            packet.put("unobservedHistory", unobservedHistory.stream().map(SelectionViews::unobservedReason).toList());
            var reports = unobservedHistory.stream()
                    .filter(row -> evaluation.lossProgress().containsKey(row.id()))
                    .map(row -> Map.of("reasonId", Long.toString(row.id()), "report",
                            evaluation.lossProgress().get(row.id())))
                    .toList();
            if (!reports.isEmpty()) {
                packet.put("missingLosses", reports);
            }
            var change = changes.get(item.assetId());
            packet.put("dateChange", change == null ? null : dateChange(change));
            frozenItems.add(packet);
        }
        var frozenEvidence = evaluation.observations().stream().map(this::evidencePacket).toList();
        ObjectNode frozenTask = json.valueToTree(FindingViews.task(task, snapshotJson(task.rangeJson())));
        frozenTask.put("task_status", "COMPLETED");
        frozenTask.put("version", version + 1);
        var now = now();
        var header =
                Map.of(
                        "task",
                        frozenTask,
                        "sealedAt",
                        now.toInstant().toString(),
                        "processedBy",
                        current.username(),
                        "processedByAccountId",
                        Long.toString(current.id()),
                        "reason",
                        input.reason().strip(),
                        "missingSynchronizationReason",
                        waiver,
                        "synchronizationDigest",
                        evaluation.synchronizationDigest(),
                        "declarationOnly",
                        true);
        String headerText = json.writeValueAsString(header);
        var itemTexts = frozenItems.stream().map(json::writeValueAsString).toList();
        var evidenceTexts = frozenEvidence.stream().map(json::writeValueAsString).toList();
        var syncTexts =
                evaluation.synchronization().stream().map(json::writeValueAsString).toList();
        String checksum =
                hash(
                        headerText
                                + "\n"
                                + String.join("\n", itemTexts)
                                + "\n"
                                + String.join("\n", evidenceTexts)
                                + "\n"
                                + String.join("\n", syncTexts));
        db.update(
                "INSERT INTO"
                    + " fams_inventory_sealed_report(task_id,task_version,timezone_id,expected_count,accepted_count,"
                    + "not_observed_count,captured_count,actor_account_id,actor_username,seal_reason,"
                    + "missing_sync_reason,sync_digest,report_sha256,snapshot_json,created_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                taskId,
                version + 1,
                zone.getId(),
                task.expectedCount(),
                accepted.size(),
                evaluation.items().size() - accepted.size(),
                task.capturedResultCount(),
                current.id(),
                current.username(),
                input.reason().strip(),
                waiver.isEmpty() ? null : waiver,
                evaluation.synchronizationDigest(),
                checksum,
                headerText,
                now);
        for (int index = 0; index < itemTexts.size(); index++) {
            var item = evaluation.items().get(index).item();
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_sealed_item(task_id,item_id,asset_id,recheck_generation,snapshot_json,"
                        + "snapshot_sha256)"
                        + " VALUES (?,?,?,?,?,?)",
                    taskId,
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
                    taskId,
                    evaluation.observations().get(index).id(),
                    evidenceTexts.get(index),
                    hash(evidenceTexts.get(index)));
        }
        for (int index = 0; index < syncTexts.size(); index++) {
            db.update(
                    "INSERT INTO"
                        + " fams_inventory_sealed_sync(task_id,account_id,snapshot_json,snapshot_sha256)"
                        + " VALUES (?,?,?,?)",
                    taskId,
                    evaluation.synchronization().get(index).accountId(),
                    syncTexts.get(index),
                    hash(syncTexts.get(index)));
        }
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
        admin(actor);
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
        for (int offset = 0; offset < items.size(); offset += 200) {
            var ids = items.subList(offset, Math.min(offset + 200, items.size())).stream()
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

    private Map<String, Object> evidencePacket(Observation observation) {
        var result = new LinkedHashMap<String, Object>();
        result.put("observation", FindingViews.observation(observation,
                snapshotJson(observation.factsJson()), snapshotJson(observation.receiptJson())));
        long id = observation.id();
        var relations = Map.<String, java.util.function.Supplier<List<?>>>of(
                "subjects", () -> sources.subjects(id).stream().map(FindingViews::subject).toList(),
                "decisions", () -> sources.decisions(id).stream().map(SelectionViews::decision).toList(),
                "transfers", () -> sources.transfers(id).stream().map(SelectionViews::transferLink).toList(),
                "repairs", () -> sources.repairs(id).stream().map(SelectionViews::repairLink).toList(),
                "disposition", () -> sources.dispositions(id).stream().map(SelectionViews::evidenceDisposition).toList(),
                "findingLinks", () -> sources.findingLinks(id).stream().map(this::findingLinkSnapshot).toList(),
                "recollections", () -> sources.recollections(id).stream().map(this::recollectionSnapshot).toList());
        relations.forEach((key, projection) -> result.put(key, projection.get()));
        return result;
    }

    private SelectionViews.SelectionEventRow selectionSnapshot(InventorySelectionRepository.Event row) {
        return new SelectionViews.SelectionEventRow(Long.toString(row.itemId()), row.recheckGeneration(),
                row.reviewVersion(), Long.toString(row.taskId()), Long.toString(row.observationId()), row.reviewStatus(),
                snapshotTime(row.verifiedObservedAt()), row.timeSource(), row.reviewedAssetVersion(),
                snapshotJson(row.physicalSnapshotJson()),
                row.movementDigest(), row.movementCount(), row.reason(), row.evidence(), Long.toString(row.actorAccountId()),
                row.actorUsername(), snapshotTime(row.recordedAt()));
    }

    private SealViews.FindingLinkSnapshot findingLinkSnapshot(InventorySealSourceRepository.FindingLink row) {
        return new SealViews.FindingLinkSnapshot(Long.toString(row.observationId()), row.dimension(), row.decisionVersion(),
                Long.toString(row.taskId()), row.linkKind(), Long.toString(row.assetId()),
                Objects.toString(row.inboundReceiptId(), null), row.ownerVersion(), snapshotTime(row.createdAt()));
    }

    private SealViews.RecollectionSnapshot recollectionSnapshot(InventorySealSourceRepository.Recollection row) {
        return new SealViews.RecollectionSnapshot(Long.toString(row.observationId()), row.dimension(), row.decisionVersion(),
                Long.toString(row.taskId()), Long.toString(row.counterObservationId()), snapshotTime(row.counterObservedAt()),
                snapshotTime(row.createdAt()));
    }

    private String snapshotTime(LocalDateTime time) {
        return time == null ? null : instant(time).toString();
    }

    private Map<String, Object> dateChange(AssetInventorySealPort.DateChange change) {
        var result = new LinkedHashMap<String, Object>();
        result.put("assetId", Long.toString(change.assetId()));
        result.put("observationId", Long.toString(change.observationId()));
        result.put("observedAt", change.observedAt().toString());
        result.put("businessDate", change.businessDate().toString());
        result.put(
                "previousDate",
                change.previousDate() == null ? null : change.previousDate().toString());
        result.put("effectiveDate", change.effectiveDate().toString());
        return result;
    }

    private Current admin(Actor actor) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) {
            throw new InventoryFailure(403, "INVENTORY_REVIEW_ADMIN_REQUIRED");
        }
        return current;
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

    private JsonNode snapshotJson(String value) {
        return value == null ? null : json.valueToTree(wire(json.readValue(value, Object.class)));
    }

    private Object wire(Object value) {
        if (value instanceof Map<?, ?> source) {
            var result = new LinkedHashMap<String, Object>();
            source.forEach(
                    (key, item) -> {
                        String field = key.toString();
                        Object content =
                                field.endsWith("_json") && item instanceof String text
                                        ? json.readValue(text, Object.class)
                                        : item;
                        result.put(
                                field,
                                item != null && (field.equals("id") || field.endsWith("_id"))
                                        ? item.toString()
                                        : wire(content));
                    });
            return result;
        }
        if (value instanceof List<?> rows) {
            return rows.stream().map(this::wire).toList();
        }
        if (value instanceof Timestamp || value instanceof java.time.LocalDateTime) {
            return instant(value).toString();
        }
        return value;
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
    }

    private Instant instant(Object value) {
        return value instanceof Timestamp time
                ? time.toInstant()
                : ((java.time.LocalDateTime) value).toInstant(java.time.ZoneOffset.UTC);
    }

    private String hash(String value) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
