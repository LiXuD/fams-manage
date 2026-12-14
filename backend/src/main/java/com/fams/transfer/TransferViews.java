package com.fams.transfer;

import com.fams.asset.AssetTransferPort;

import com.fasterxml.jackson.annotation.JsonInclude;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Typed wire shapes of the transfer domain, mirroring contracts/fams-core-v1.yaml.
 * Identifiers are strings, timestamps are ISO instants and stored snapshots stay raw JSON,
 * exactly as the previous row-projection responses serialized them.
 */
public final class TransferViews {
    private TransferViews() {
    }

    /** Responses persisted in idempotency records expose their resource identity. */
    public sealed interface Reply permits Detail, Item, UnavailableReceipt {
        String id();

        long version();
    }

    public record Page<T>(List<T> items, long total, int page, int pageSize) {
        public Page {
            items = items == null ? null : List.copyOf(items);
        }
    }

    public record CatalogPage(List<CatalogChoice> items, int page, int pageSize) {
        public CatalogPage {
            items = items == null ? null : List.copyOf(items);
        }
    }

    public sealed interface CatalogChoice
            permits PersonnelChoice, OrganizationChoice, WarehouseChoice, LocationChoice, EmployeeChoice {
    }

    public record PersonnelChoice(String id, String name, long version, String status, String organizationId)
            implements CatalogChoice {
    }

    public record OrganizationChoice(String id, String name, long version) implements CatalogChoice {
    }

    public record WarehouseChoice(String id, String name, long version) implements CatalogChoice {
    }

    public record LocationChoice(String id, String name, long version, String warehouseId, String locationType)
            implements CatalogChoice {
    }

    public record EmployeeChoice(String id, String name, long version, String organizationId, long sharedEligible)
            implements CatalogChoice {
    }

    public record EligibleAsset(
            String id,
            String assetCode,
            String name,
            long version,
            String lifecycleStatus,
            String custodyType,
            String owningOrganizationId,
            String usingOrganizationId,
            String responsibleEmployeeId,
            String departmentResponsibleEmployeeId,
            String storageWarehouseId,
            String currentLocationId) {
    }

    /** List rows carry only the request header; detail adds items, events and quantities. */
    public record Summary(
            String id,
            String creatorAccountId,
            String reason,
            String requestStatus,
            long version,
            String decidedBy,
            String decisionReason,
            Long approvedVersion,
            String processorAccountId,
            String createdAt,
            String updatedAt,
            String decidedAt,
            long ownershipVersion) {
    }

    public record Detail(
            String id,
            String creatorAccountId,
            String reason,
            String requestStatus,
            long version,
            String decidedBy,
            String decisionReason,
            Long approvedVersion,
            String processorAccountId,
            String createdAt,
            String updatedAt,
            String decidedAt,
            long ownershipVersion,
            List<Item> items,
            List<Event> events,
            long totalQuantity,
            long completedQuantity,
            long cancelledQuantity,
            long pendingQuantity,
            long sourceGroups,
            long targetGroups,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<LocationGroup> sourceLocationGroups,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<LocationGroup> targetLocationGroups) implements Reply {
        public Detail {
            items = items == null ? null : List.copyOf(items);
            events = events == null ? null : List.copyOf(events);
            sourceLocationGroups = sourceLocationGroups == null ? null : List.copyOf(sourceLocationGroups);
            targetLocationGroups = targetLocationGroups == null ? null : List.copyOf(targetLocationGroups);
        }
    }

    public record LocationGroup(String warehouseId, String locationId, long quantity) {}

    private record LocationKey(String warehouseId, String locationId) {}

    public record Item(
            String id,
            String requestId,
            String assetId,
            long assetVersion,
            JsonNode sourceSnapshot,
            JsonNode targetSnapshot,
            String receiverEmployeeId,
            Boolean receiptRequired,
            String itemStatus,
            long version,
            String destination,
            String deliveryEvidence,
            String deliveredAt,
            String receiptDeadlineAt,
            String completedAt,
            String completedBy,
            JsonNode afterSnapshot,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long lockVersion) implements Reply {
    }

    public record Event(
            String id, String itemId, String eventType, String actorAccountId, String occurredAt, JsonNode detail) {
    }

    public record PendingReceipt(
            String id,
            String requestId,
            String itemStatus,
            long version,
            String destination,
            String deliveredAt,
            String receiptDeadlineAt,
            String assetCode,
            String name,
            long requestVersion) {
    }

    public record Grant(String grant, String itemId, long itemVersion, long requestVersion, String expiresAt) {
    }

    public record UnavailableReceipt(String id, long version, boolean recorded) implements Reply {
    }

    public record Operator(String id, String name) {
    }

    public record ReassignmentSnapshot(
            String id,
            long version,
            long ownershipVersion,
            String processorAccountId,
            List<Item> items,
            List<Operator> operators,
            @JsonInclude(JsonInclude.Include.NON_NULL) String unavailableReason) {
        public ReassignmentSnapshot {
            items = items == null ? null : List.copyOf(items);
            operators = operators == null ? null : List.copyOf(operators);
        }
    }

    public record EmployeeRef(String id, String name, String status, String organizationId) {
    }

    public record HandoverAsset(
            String id,
            String assetCode,
            String name,
            String lifecycleStatus,
            String exceptionStatus,
            String custodyType,
            long version,
            String currentLocationId,
            String usingOrganizationId,
            String businessType,
            String businessId) {
    }

    public record PendingReceiptRef(String id, String requestId, String itemStatus) {
    }

    public record ProcessingTransferRef(String id, String requestStatus) {
    }

    // expectedReturnDate stays the raw JDBC value: DATE columns have surfaced as both
    // java.sql.Date and LocalDate across driver versions, and the wire passes them through.
    public record OpenLoanRef(String id, String assetId, Object expectedReturnDate, String relationStatus) {
    }

    public record OpenReturnRef(String id, String assetId, String returnStatus) {
    }

    public record OpenRequisitionRef(String id, String requestNo, String requestStatus) {
    }

    public record PersonnelHandover(
            EmployeeRef employee,
            List<HandoverAsset> assets,
            List<PendingReceiptRef> pendingReceipts,
            List<ProcessingTransferRef> processingTransfers,
            List<OpenLoanRef> openLoans,
            List<OpenReturnRef> openReturns,
            List<OpenRequisitionRef> openRequisitions,
            List<String> openInventoryTaskIds,
            List<String> openRepairIds) {
        public PersonnelHandover {
            openInventoryTaskIds = List.copyOf(openInventoryTaskIds);
            openRepairIds = List.copyOf(openRepairIds);
            assets = assets == null ? null : List.copyOf(assets);
            pendingReceipts = pendingReceipts == null ? null : List.copyOf(pendingReceipts);
            processingTransfers = processingTransfers == null ? null : List.copyOf(processingTransfers);
            openLoans = openLoans == null ? null : List.copyOf(openLoans);
            openReturns = openReturns == null ? null : List.copyOf(openReturns);
            openRequisitions = openRequisitions == null ? null : List.copyOf(openRequisitions);
        }
    }

    /** Stored target snapshots keep string identifiers; the shape is persisted verbatim. */
    public record TargetWire(
            String owningOrganizationId,
            String custodyType,
            String usingOrganizationId,
            String employeeId,
            String warehouseId,
            String locationId,
            AssetTransferPort.ReferenceVersions referenceVersions) {}

    public record SourceView(
            String id,
            long version,
            String assetCode,
            String name,
            String owningOrganizationId,
            String custodyType,
            String usingOrganizationId,
            String responsibleEmployeeId,
            String departmentResponsibleEmployeeId,
            String storageWarehouseId,
            String currentLocationId,
            String lifecycleStatus,
            String exceptionStatus,
            String cardStage,
            String parameterVersionId) {
    }

    public record PhysicalView(String destination, String deliveryEvidence, String deliveredAt,
            String receiptDeadlineAt) {
    }

    public record TargetChangeContext(
            String businessType,
            String businessId,
            String itemId,
            long version,
            long approvedVersion,
            long itemVersion,
            String itemStatus,
            String assetId,
            long assetVersion,
            String assetCode,
            String processorAccountId,
            long ownershipVersion,
            long lockVersion,
            TargetWire target,
            SourceView source,
            PhysicalView physical) implements com.fams.targetchange.TargetChangeViews.Context {
    }

    static Summary summary(TransferReadRepository.Summary row) {
        return new Summary(
                Long.toString(row.id()), Long.toString(row.creatorAccountId()), row.reason(), row.requestStatus(),
                row.version(), Objects.toString(row.decidedBy(), null), row.decisionReason(), row.approvedVersion(),
                Objects.toString(row.processorAccountId(), null), time(row.createdAt()), time(row.updatedAt()),
                time(row.decidedAt()), row.ownershipVersion());
    }

    private static String time(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC).toString();
    }

    static Detail detail(
            TransferReadRepository.Summary request, List<Item> items, List<Event> events,
            long sourceGroups, long targetGroups) {
        var header = summary(request);
        return new Detail(
                header.id(),
                header.creatorAccountId(),
                header.reason(),
                header.requestStatus(),
                header.version(),
                header.decidedBy(),
                header.decisionReason(),
                header.approvedVersion(),
                header.processorAccountId(),
                header.createdAt(),
                header.updatedAt(),
                header.decidedAt(),
                header.ownershipVersion(),
                items,
                events,
                items.size(),
                items.stream().filter(i -> "COMPLETED".equals(i.itemStatus())).count(),
                items.stream().filter(i -> "CANCELLED".equals(i.itemStatus())).count(),
                items.stream()
                        .filter(i -> !List.of("COMPLETED", "CANCELLED").contains(i.itemStatus()))
                        .count(),
                sourceGroups,
                targetGroups,
                locationGroups(items, item -> new LocationKey(
                        item.sourceSnapshot().path("storage_warehouse_id").asText(null),
                        item.sourceSnapshot().path("current_location_id").asText(null))),
                locationGroups(items, item -> new LocationKey(
                        item.targetSnapshot().path("warehouseId").asText(null),
                        item.targetSnapshot().path("locationId").asText(null))));
    }

    private static List<LocationGroup> locationGroups(List<Item> items, Function<Item, LocationKey> location) {
        var quantities = new LinkedHashMap<LocationKey, Long>();
        for (Item item : items) {
            quantities.merge(location.apply(item), 1L, Long::sum);
        }
        return quantities.entrySet().stream()
                .map(entry -> new LocationGroup(entry.getKey().warehouseId(), entry.getKey().locationId(),
                        entry.getValue()))
                .toList();
    }

    static Item item(ObjectMapper json, TransferReadRepository.Item row) {
        return item(json, row, null);
    }

    static Item item(ObjectMapper json, TransferReadRepository.Item row, Long lockVersion) {
        return new Item(
                Long.toString(row.id()), Long.toString(row.requestId()), Long.toString(row.assetId()),
                row.assetVersion(), json.readTree(row.sourceSnapshotJson()), wireTarget(json, row.targetSnapshotJson()),
                Objects.toString(row.receiverEmployeeId(), null), row.receiptRequired(), row.itemStatus(),
                row.version(), row.destination(), row.deliveryEvidence(), time(row.deliveredAt()),
                time(row.receiptDeadlineAt()),
                time(row.completedAt()), Objects.toString(row.completedBy(), null),
                row.afterSnapshotJson() == null ? null : json.readTree(row.afterSnapshotJson()), lockVersion);
    }

    static Event event(ObjectMapper json, TransferReadRepository.Event row) {
        return new Event(
                Long.toString(row.id()), Objects.toString(row.itemId(), null), row.eventType(),
                Long.toString(row.actorAccountId()), time(row.occurredAt()), json.readTree(row.detailJson()));
    }

    static EligibleAsset eligibleAsset(TransferReadRepository.Asset row) {
        return new EligibleAsset(
                Long.toString(row.id()),
                row.assetCode(),
                row.name(),
                row.version(),
                row.lifecycleStatus(),
                row.custodyType(),
                Objects.toString(row.owningOrganizationId(), null),
                Objects.toString(row.usingOrganizationId(), null),
                Objects.toString(row.responsibleEmployeeId(), null),
                Objects.toString(row.departmentResponsibleEmployeeId(), null),
                Objects.toString(row.storageWarehouseId(), null),
                Objects.toString(row.currentLocationId(), null));
    }

    static PendingReceipt pendingReceipt(TransferReadRepository.Pending row) {
        return new PendingReceipt(
                Long.toString(row.id()),
                Long.toString(row.requestId()),
                row.itemStatus(),
                row.version(),
                row.destination(),
                time(row.deliveredAt()),
                time(row.receiptDeadlineAt()),
                row.assetCode(),
                row.name(),
                row.requestVersion());
    }

    static CatalogChoice catalogChoice(String kind, TransferReadRepository.Catalog row) {
        return switch (kind) {
            case "personnel" -> new PersonnelChoice(
                    Long.toString(row.id()), row.name(), row.version(),
                    row.status(), Objects.toString(row.organizationId(), null));
            case "organization" -> new OrganizationChoice(
                    Long.toString(row.id()), row.name(), row.version());
            case "warehouse" -> new WarehouseChoice(
                    Long.toString(row.id()), row.name(), row.version());
            case "location" -> new LocationChoice(
                    Long.toString(row.id()), row.name(), row.version(),
                    Objects.toString(row.warehouseId(), null), row.locationType());
            case "employee" -> new EmployeeChoice(
                    Long.toString(row.id()), row.name(), row.version(),
                    Objects.toString(row.organizationId(), null), row.sharedEligible());
            default -> throw new TransferFailure("TRANSFER_CATALOG_NOT_FOUND", 404);
        };
    }

    static EmployeeRef employeeRef(TransferReadRepository.Employee row) {
        return new EmployeeRef(
                Long.toString(row.id()), row.name(), row.status(), Objects.toString(row.organizationId(), null));
    }

    static HandoverAsset handoverAsset(TransferReadRepository.HandoverAsset row) {
        return new HandoverAsset(
                Long.toString(row.id()),
                row.assetCode(),
                row.name(),
                row.lifecycleStatus(),
                row.exceptionStatus(),
                row.custodyType(),
                row.version(),
                Objects.toString(row.currentLocationId(), null),
                Objects.toString(row.usingOrganizationId(), null),
                row.businessType(),
                Objects.toString(row.businessId(), null));
    }

    static PendingReceiptRef pendingReceiptRef(TransferReadRepository.ReceiptRef row) {
        return new PendingReceiptRef(Long.toString(row.id()), Long.toString(row.requestId()), row.itemStatus());
    }

    static ProcessingTransferRef processingTransferRef(TransferReadRepository.Processing row) {
        return new ProcessingTransferRef(Long.toString(row.id()), row.requestStatus());
    }

    static OpenLoanRef openLoanRef(TransferReadRepository.Loan row) {
        return new OpenLoanRef(
                Long.toString(row.id()), Long.toString(row.assetId()),
                row.expectedReturnDate(), row.relationStatus());
    }

    static OpenReturnRef openReturnRef(TransferReadRepository.Return row) {
        return new OpenReturnRef(Long.toString(row.id()), Long.toString(row.assetId()), row.returnStatus());
    }

    static OpenRequisitionRef openRequisitionRef(TransferReadRepository.Requisition row) {
        return new OpenRequisitionRef(Long.toString(row.id()), row.requestNo(),
                row.requestStatus());
    }

    static Operator operator(TransferReadRepository.Operator row) {
        return new Operator(Long.toString(row.id()), row.name());
    }

    static TargetWire targetWire(AssetTransferPort.Target target) {
        return new TargetWire(
                target.owningOrganizationId() == null ? null : target.owningOrganizationId().toString(),
                target.custodyType(),
                target.usingOrganizationId() == null ? null : target.usingOrganizationId().toString(),
                target.employeeId() == null ? null : target.employeeId().toString(),
                target.warehouseId() == null ? null : target.warehouseId().toString(),
                Long.toString(target.locationId()),
                target.referenceVersions());
    }

    static SourceView sourceView(AssetTransferPort.Snapshot source) {
        return new SourceView(
                source.id().toString(),
                source.version(),
                source.assetCode(),
                source.name(),
                source.owningOrganizationId() == null ? null : source.owningOrganizationId().toString(),
                source.custodyType(),
                source.usingOrganizationId() == null ? null : source.usingOrganizationId().toString(),
                source.responsibleEmployeeId() == null ? null : source.responsibleEmployeeId().toString(),
                source.departmentResponsibleEmployeeId() == null
                        ? null
                        : source.departmentResponsibleEmployeeId().toString(),
                source.storageWarehouseId() == null ? null : source.storageWarehouseId().toString(),
                source.currentLocationId().toString(),
                source.lifecycleStatus(),
                source.exceptionStatus(),
                source.cardStage(),
                source.parameterVersionId().toString());
    }

    static PhysicalView physical(TransferReadRepository.Item row) {
        return new PhysicalView(row.destination(), row.deliveryEvidence(), time(row.deliveredAt()),
                time(row.receiptDeadlineAt()));
    }

    private static JsonNode wireTarget(ObjectMapper json, String value) {
        var node = json.readTree(value);
        if (node instanceof ObjectNode target) {
            for (String field : List.of("owningOrganizationId", "usingOrganizationId",
                    "employeeId", "warehouseId", "locationId")) {
                var identifier = target.get(field);
                if (identifier != null && identifier.isIntegralNumber()) {
                    target.put(field, identifier.asText());
                }
            }
        }
        return node;
    }
}
