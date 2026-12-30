package com.fams.inventory;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.asset.AssetInventorySealPort;
import com.fams.inventory.InventoryNormalReviewRepository.Observation;
import com.fams.inventory.InventorySelectionRepository.Review;
import com.fams.inventory.InventoryTaskRepository.Item;
import com.fams.loss.InventoryLossPort;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.stream.Collectors;

/** Projects locked rows in report order. Only the current batch holds decoded child rows. */
final class InventorySealSnapshots {
    private static final int BATCH_SIZE = 200;
    private final InventorySealSourceRepository sources;
    private final ObjectMapper json;

    record ReviewedItem(Item item, Review review) { }

    InventorySealSnapshots(InventorySealSourceRepository sources, ObjectMapper json) {
        this.sources = sources;
        this.json = json;
    }

    List<String> items(List<ReviewedItem> items, Map<Long, AssetInventoryReviewPort.Context> contexts,
            Map<Long, InventoryLossPort.Progress> lossProgress, Map<Long, AssetInventorySealPort.DateChange> changes) {
        var texts = new ArrayList<String>(items.size());
        for (int offset = 0; offset < items.size(); offset += BATCH_SIZE) {
            var batch = items.subList(offset, Math.min(offset + BATCH_SIZE, items.size()));
            var ids = batch.stream().map(row -> row.item().id()).toList();
            var selections = sources.selectionHistory(ids).stream()
                    .collect(Collectors.groupingBy(InventorySelectionRepository.Event::itemId));
            var reasons = sources.reasonHistory(ids).stream()
                    .collect(Collectors.groupingBy(InventoryReadinessRepository.Reason::itemId));
            for (var reviewed : batch) {
                var item = reviewed.item();
                texts.add(itemText(reviewed, contexts.get(item.assetId()), changes.get(item.assetId()),
                        selections.getOrDefault(item.id(), List.of()), reasons.getOrDefault(item.id(), List.of()),
                        lossProgress));
            }
        }
        return texts;
    }

    private String itemText(ReviewedItem reviewed, AssetInventoryReviewPort.Context context,
            AssetInventorySealPort.DateChange change, List<InventorySelectionRepository.Event> selections,
            List<InventoryReadinessRepository.Reason> unobservedHistory, Map<Long, InventoryLossPort.Progress> lossProgress) {
        var item = reviewed.item();
        var packet = new LinkedHashMap<String, Object>();
        packet.put("item", FindingViews.item(item, snapshotJson(item.snapshotJson())));
        ObjectNode reviewSnapshot = json.valueToTree(FindingViews.normalReviewState(reviewed.review()));
        reviewSnapshot.put("asset_id", Long.toString(item.assetId()));
        packet.put("review", reviewSnapshot);
        packet.put("current", json.readValue(context.snapshotJson(), Object.class));
        packet.put("selectionHistory", selections.stream().map(this::selectionSnapshot).toList());
        packet.put("unobservedHistory", unobservedHistory.stream().map(SelectionViews::unobservedReason).toList());
        var reports = unobservedHistory.stream()
                .filter(row -> lossProgress.containsKey(row.id()))
                .map(row -> Map.of("reasonId", Long.toString(row.id()), "report", lossProgress.get(row.id())))
                .toList();
        if (!reports.isEmpty()) {
            packet.put("missingLosses", reports);
        }
        packet.put("dateChange", change == null ? null : dateChange(change));
        return json.writeValueAsString(packet);
    }

    List<String> evidence(List<Observation> observations) {
        var texts = new ArrayList<String>(observations.size());
        for (int offset = 0; offset < observations.size(); offset += BATCH_SIZE) {
            var batch = observations.subList(offset, Math.min(offset + BATCH_SIZE, observations.size()));
            var ids = batch.stream().map(Observation::id).toList();
            var relations = relations(ids);
            for (Observation observation : batch) {
                var packet = new LinkedHashMap<String, Object>();
                packet.put("observation", FindingViews.observation(observation,
                        snapshotJson(observation.factsJson()), snapshotJson(observation.receiptJson())));
                relations.forEach((key, rows) -> packet.put(key, rows.apply(observation.id())));
                texts.add(json.writeValueAsString(packet));
            }
        }
        return texts;
    }

    // Keep the original Map.of keys and iteration contract used to build existing snapshot texts.
    private Map<String, LongFunction<List<?>>> relations(List<Long> ids) {
        return Map.of(
                "subjects", group(sources.subjects(ids), InventorySelectionRepository.Subject::observationId,
                        FindingViews::subject),
                "decisions", group(sources.decisions(ids), InventorySelectionRepository.Decision::observationId,
                        SelectionViews::decision),
                "transfers", group(sources.transfers(ids), InventorySelectionRepository.TransferLink::observationId,
                        SelectionViews::transferLink),
                "repairs", group(sources.repairs(ids), InventorySelectionRepository.RepairLink::observationId,
                        SelectionViews::repairLink),
                "disposition", group(sources.dispositions(ids), InventorySelectionRepository.Disposition::observationId,
                        SelectionViews::evidenceDisposition),
                "findingLinks", group(sources.findingLinks(ids), InventorySealSourceRepository.FindingLink::observationId,
                        this::findingLinkSnapshot),
                "recollections", group(sources.recollections(ids), InventorySealSourceRepository.Recollection::observationId,
                        this::recollectionSnapshot));
    }

    private static <T, R> LongFunction<List<?>> group(List<T> rows, Function<T, Long> observationId,
            Function<T, R> projection) {
        var grouped = rows.stream().collect(Collectors.groupingBy(observationId,
                Collectors.mapping(projection, Collectors.toList())));
        return id -> grouped.getOrDefault(id, List.of());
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
        return time == null ? null : time.toInstant(ZoneOffset.UTC).toString();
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

    JsonNode snapshotJson(String value) {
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
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant().toString();
        }
        if (value instanceof LocalDateTime time) {
            return snapshotTime(time);
        }
        return value;
    }
}
