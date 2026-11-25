package com.fams.asset;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fams.asset.AssetSearchQuery.BorrowOverdue;
import com.fams.asset.AssetSearchQuery.BusinessReference;
import com.fams.auth.AssetActorContext.Actor;
import com.fams.masterdata.AssetMasterDataPort;
import com.fams.product.contract.model.Asset;
import com.fams.product.contract.model.AssetCardStage;
import com.fams.product.contract.model.AssetCopyResult;
import com.fams.product.contract.model.AssetCreateRequest;
import com.fams.product.contract.model.AssetCreatorReference;
import com.fams.product.contract.model.AssetCustodySummaryOneOf;
import com.fams.product.contract.model.AssetCustodySummaryOneOf1;
import com.fams.product.contract.model.AssetCustodySummaryOneOf2;
import com.fams.product.contract.model.AssetException;
import com.fams.product.contract.model.AssetLifecycle;
import com.fams.product.contract.model.AssetQrAccessResult;
import com.fams.product.contract.model.AssetTag;
import com.fams.product.contract.model.AssetTagBatchPrintItem;
import com.fams.product.contract.model.AssetTagBatchPrintJob;
import com.fams.product.contract.model.AssetTagBatchPrintRequest;
import com.fams.product.contract.model.AssetTagPrintJob;
import com.fams.product.contract.model.AssetTagPrintJobResult;
import com.fams.product.contract.model.AssetTagPrintJobStatus;
import com.fams.product.contract.model.AssetTagReplacementResult;
import com.fams.product.contract.model.AssetTimelineEvent;
import com.fams.product.contract.model.AssetUpdateRequest;
import com.fams.product.contract.model.CatalogReference;
import com.fams.product.contract.model.EmployeeReference;
import com.fams.product.contract.model.OrganizationReference;
import com.fams.product.contract.model.UsageMode;
import com.fams.product.contract.model.PageAsset;
import com.fams.product.contract.model.PageAssetTimelineEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Profile("fams-product")
@Service
class AssetService {
    private final AssetRepository assetRepository;
    private final AssetMasterDataPort masterData;
    private final AssetSecretCodec codec;
    private final ObjectMapper json;
    private final Clock clock;
    private final String enterpriseName;

    AssetService(AssetRepository assetRepository, AssetMasterDataPort masterData, AssetSecretCodec codec,
            ObjectMapper json, Clock authClock,
            @Value("${fams.asset.enterprise-name:FAMS}") String enterpriseName) {
        this.assetRepository = assetRepository;
        this.masterData = masterData;
        this.codec = codec;
        this.json = json;
        this.clock = authClock;
        this.enterpriseName = enterpriseName;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageAsset list(Actor actor, int page, int pageSize, Map<String, String> query) {
        if (page < 1 || pageSize < 1 || pageSize > 200) {
            throw AssetOperationException.invalid("ASSET_FILTER_INVALID", "Invalid page range.");
        }
        int offset = Math.toIntExact((long) (page - 1) * pageSize);
        AssetSearchQuery filters = filters(query);
        List<AssetLedgerRow> rows = assetRepository.list(actor.id(), filters, pageSize, offset);
        Map<String, Map<Long, AssetReferenceRow>> references = listReferences(rows);
        List<Asset> items = rows.stream().map(row -> toAsset(row, (id, kind) ->
                id == null ? null : references.getOrDefault(kind, Map.of()).get(id))).toList();
        return new PageAsset(page, pageSize,
                assetRepository.count(actor.id(), filters), items);
    }

    AssetSearchQuery filters(Map<String, String> query) {
        String assetCode = null;
        String name = null;
        String serialNumber = null;
        Long assetCategoryId = null;
        String lifecycle = null;
        String exception = null;
        String usageMode = null;
        Long warehouseId = null;
        Long locationId = null;
        Long organizationId = null;
        Long usingOrganizationId = null;
        Long responsibleEmployeeId = null;
        Long departmentResponsibleEmployeeId = null;
        LocalDate inboundDateFrom = null;
        LocalDate inboundDateTo = null;
        LocalDate lastInventoryDateFrom = null;
        LocalDate lastInventoryDateTo = null;
        LocalDate inventoryBefore = null;
        Boolean longUninventoried = null;
        Long currentProcessorId = null;
        BusinessReference businessReference = null;
        BorrowOverdue borrowOverdue = null;
        Set<String> filterFields = new HashSet<>();
        for (var entry : query.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (value == null || value.isBlank() || "page".equals(key) || "pageSize".equals(key)) {
                continue;
            }
            switch (key) {
                case "assetCode" -> assetCode = value.strip();
                case "name" -> name = value.strip();
                case "serialNumber" -> serialNumber = value.strip().toUpperCase(Locale.ROOT);
                case "assetCategoryId" -> assetCategoryId = parseId(value);
                case "warehouseId" -> warehouseId = parseId(value);
                case "locationId" -> locationId = parseId(value);
                case "organizationId" -> organizationId = parseId(value);
                case "usingOrganizationId" -> usingOrganizationId = parseId(value);
                case "responsibleEmployeeId" -> responsibleEmployeeId = parseId(value);
                case "departmentResponsibleEmployeeId" -> departmentResponsibleEmployeeId = parseId(value);
                case "lifecycle" -> lifecycle = enumName(AssetLifecycle.class, value);
                case "exception" -> exception = enumName(AssetException.class, value);
                case "usageMode" -> usageMode = enumName(UsageMode.class, value);
                case "inboundDateFrom" -> inboundDateFrom = filterDate(value);
                case "inboundDateTo" -> inboundDateTo = filterDate(value);
                case "lastInventoryDateFrom" -> lastInventoryDateFrom = filterDate(value);
                case "lastInventoryDateTo" -> lastInventoryDateTo = filterDate(value);
                case "inventoryBefore" -> inventoryBefore = filterDate(value);
                case "borrowOverdue" -> borrowOverdue = borrowOverdue(value);
                case "currentProcessorId" -> {
                    long id = businessReferenceId(value.strip());
                    if (id == 0) {
                        throw AssetOperationException.invalid("ASSET_FILTER_INVALID", "An account ID is invalid.");
                    }
                    currentProcessorId = id;
                }
                case "businessReference" -> {
                    String reference = required(value, 128, "ASSET_FILTER_INVALID");
                    businessReference = new BusinessReference(businessReferenceId(reference), reference);
                }
                case "longUninventoried" -> {
                    if (!"true".equals(value) && !"false".equals(value)) {
                        throw AssetOperationException.invalid("ASSET_FILTER_INVALID", "A boolean filter is invalid.");
                    }
                    longUninventoried = Boolean.parseBoolean(value);
                }
                default -> throw AssetOperationException.invalid("ASSET_FILTER_INVALID",
                        "An unknown asset filter was supplied.");
            }
            filterFields.add(key);
        }
        if (longUninventoried != null && inventoryBefore == null) {
            throw AssetOperationException.invalid("ASSET_FILTER_INVALID",
                    "Select a cutoff date for the inventory filter.");
        }
        return new AssetSearchQuery(assetCode, name, serialNumber, assetCategoryId, lifecycle, exception, usageMode,
                warehouseId, locationId, organizationId, usingOrganizationId, responsibleEmployeeId,
                departmentResponsibleEmployeeId, inboundDateFrom, inboundDateTo, lastInventoryDateFrom,
                lastInventoryDateTo, inventoryBefore, longUninventoried, currentProcessorId, businessReference,
                borrowOverdue, Collections.unmodifiableSet(filterFields));
    }

    private static LocalDate filterDate(String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            throw AssetOperationException.invalid("ASSET_FILTER_INVALID", "A date filter is invalid.");
        }
    }

    private static long businessReferenceId(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) { return 0; }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException outOfRange) {
            return 0;
        }
    }

    private BorrowOverdue borrowOverdue(String value) {
        if (!"true".equals(value) && !"false".equals(value)) {
            throw AssetOperationException.invalid("ASSET_FILTER_INVALID", "A boolean filter is invalid.");
        }
        Instant now = clock.instant();
        LocalDate utcDate = now.atZone(ZoneOffset.UTC).toLocalDate();
        // Only due dates within one day of UTC need the loan's exact local date.
        LocalDate earliest = utcDate.minusDays(1);
        LocalDate latest = utcDate.plusDays(1);
        Map<String, String> datesByZone = new HashMap<>();
        for (String name : assetRepository.candidateLoanTimezones(earliest, latest)) {
            datesByZone.put(name, now.atZone(ZoneId.of(name)).toLocalDate().toString());
        }
        return new BorrowOverdue(Boolean.parseBoolean(value), earliest, latest, json.writeValueAsString(datesByZone));
    }

    private <T extends Enum<T>> String enumName(Class<T> type, String value) {
        try { return Enum.valueOf(type, value).name(); }
        catch (IllegalArgumentException exception) {
            throw AssetOperationException.invalid("ASSET_FILTER_INVALID", "A status filter is invalid.");
        }
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public Asset get(Actor actor, long id) {
        return toAsset(visible(actor, id, false));
    }

    @Transactional
    public Asset update(Actor actor, long id, long expectedVersion,
            AssetUpdateRequest request, String key) {
        String operation = "updateAsset";
        String digest = digest(operation, id + ":" + expectedVersion + ":"
                + json.writeValueAsString(request));
        Asset replay = replay(actor.id(), operation, key, digest, Asset.class);
        if (replay != null) { return replay; }
        AssetLedgerRow current = visible(actor, id, true);
        checkVersion(current, expectedVersion);
        if (assetRepository.factoryReplacement(id) != 0
                && (request.getSource() != null && !"FACTORY_REPLACEMENT".equals(request.getSource())
                    || request.getSerialNumber() != null && !java.util.Objects.equals(
                            optional(request.getSerialNumber(), 128), current.serialNumber()))) {
            throw AssetOperationException.conflict("ASSET_REPLACEMENT_ORIGIN_IMMUTABLE",
                    "Replacement source and registered serial are immutable.");
        }
        String stage = current.cardStage();
        if ("PENDING_INBOUND".equals(stage)) {
            throw AssetOperationException.conflict("ASSET_PENDING_INBOUND",
                    "A submitted card cannot be directly edited.");
        }
        if ("CANCELLED".equals(stage)) {
            throw AssetOperationException.conflict("ASSET_NOT_DRAFT", "A cancelled card is immutable.");
        }
        if ("DRAFT".equals(stage) && current.creatorAccountId() != actor.id()) {
            throw AssetOperationException.notFound();
        }
        if ("ACTIVE".equals(stage) && (request.getCategory() != null
                || request.getOrganization() != null
                || request.getPlannedInboundWarehouse() != null
                || request.getPlannedInboundLocation() != null)) {
            throw AssetOperationException.conflict("ASSET_FIELD_NOT_EDITABLE",
                    "Identity and custody changes require a formal business process.");
        }
        Map<String, Object> values = updateValues(current);
        if (request.getName() != null) {
            values.put("name", required(request.getName(), 256, "ASSET_NAME_REQUIRED")); }
        if (request.getCategory() != null) {
            putReference(values, "categoryId", request.getCategory(), "category"); }
        if (request.getOrganization() != null) {
            putReference(values, "organizationId", request.getOrganization(), "organization"); }
        if (request.getPlannedInboundWarehouse() != null) {
            putReference(values, "warehouseId", request.getPlannedInboundWarehouse(), "warehouse"); }
        if (request.getPlannedInboundLocation() != null) {
            putReference(values, "locationId", request.getPlannedInboundLocation(), "location"); }
        if (request.getBrand() != null) {
            putReference(values, "brandId", request.getBrand(), "brand"); }
        if (request.getManufacturer() != null) {
            putReference(values, "manufacturerId", request.getManufacturer(), "manufacturer"); }
        if (request.getModel() != null) { values.put("model", optional(request.getModel(), 128)); }
        if (request.getUnit() != null) { values.put("unit", optional(request.getUnit(), 32)); }
        if (request.getSerialNumber() != null) {
            String serial = optional(request.getSerialNumber(), 128);
            values.put("serial", serial);
            values.put("serialNormalized", serial == null ? null : serial.toUpperCase(Locale.ROOT));
        }
        if (request.getAcquisitionDate() != null) {
            values.put("acquisitionDate", request.getAcquisitionDate()); }
        if (request.getWarrantyExpiryDate() != null) {
            values.put("warrantyDate", request.getWarrantyExpiryDate()); }
        if (request.getServiceProvider() != null) {
            values.put("provider", optional(request.getServiceProvider(), 256)); }
        if (request.getServiceContact() != null) {
            values.put("contact", optional(request.getServiceContact(), 128)); }
        if (request.getServicePhone() != null) {
            values.put("phoneCiphertext", codec.encrypt(optional(request.getServicePhone(), 32))); }
        if (request.getSource() != null) { values.put("source", optional(request.getSource(), 128)); }
        if (request.getNotes() != null) { values.put("notes", optional(request.getNotes(), 2000)); }
        if (request.getExtensionValues() != null && !request.getExtensionValues().isEmpty()) {
            validateExtensions((Long) values.get("categoryId"), request.getExtensionValues());
            values.put("extensionJson", json.writeValueAsString(request.getExtensionValues()));
        }
        if (request.getAttachments() != null && !request.getAttachments().isEmpty()) {
            throw AssetOperationException.invalid("ASSET_ATTACHMENT_UNAVAILABLE",
                    "Attachments require the D6-09 storage adapter.");
        }
        Long locationId = (Long) values.get("locationId");
        Long warehouseId = (Long) values.get("warehouseId");
        Map<String, Object> location = locationId == null ? null : assetRepository.location(locationId);
        if (locationId != null && (location == null || warehouseId == null
                || number(location, "warehouse_id") != warehouseId)) {
            throw AssetOperationException.conflict("ASSET_MASTER_DATA_DISABLED",
                    "The planned location is outside its warehouse.");
        }
        values.put("id", id);
        values.put("version", expectedVersion);
        values.put("actorId", actor.id());
        values.put("now", now());
        if (assetRepository.update(values) != 1) { throw versionConflict(); }
        event(actor, id, "ASSET_UPDATED", "Asset card corrected", expectedVersion, expectedVersion + 1);
        Asset result = get(actor, id);
        record(actor.id(), operation, key, digest, 200, result, id, result.getVersion());
        return result;
    }

    private Map<String, Object> updateValues(AssetLedgerRow current) {
        Map<String, Object> values = new HashMap<>();
        values.put("name", current.name());
        values.put("categoryId", current.categoryId());
        values.put("organizationId", current.owningOrganizationId());
        values.put("warehouseId", current.plannedInboundWarehouseId());
        values.put("locationId", current.plannedInboundLocationId());
        values.put("brandId", current.brandId());
        values.put("manufacturerId", current.manufacturerId());
        values.put("model", current.model());
        values.put("unit", current.unit());
        values.put("serial", current.serialNumber());
        values.put("serialNormalized", current.serialNumberNormalized());
        values.put("acquisitionDate", current.acquisitionDate());
        values.put("warrantyDate", current.warrantyExpiryDate());
        values.put("provider", current.serviceProvider());
        values.put("contact", current.serviceContact());
        values.put("phoneCiphertext", current.servicePhoneCiphertext());
        values.put("source", current.sourceText());
        values.put("notes", current.notes());
        values.put("extensionJson", current.extensionValuesJson());
        return values;
    }

    @Transactional
    public Asset create(Actor actor, AssetCreateRequest request, String key) {
        String operation = "createAsset";
        String digest = digest(operation, json.writeValueAsString(request));
        Asset replay = replay(actor.id(), operation, key, digest, Asset.class);
        if (replay != null) { return replay; }
        Map<String, Object> values = draftValues(actor, request, null);
        Long categoryId = (Long) values.get("categoryId");
        var allocated = masterData.reserveAssetCodes(categoryId, 1).getFirst();
        values.put("code", allocated.code());
        assetRepository.insert(values);
        long id = ((Number) values.get("id")).longValue();
        masterData.markUsed(allocated.reservationId());
        issueTag(id, (Instant) values.get("now"));
        event(actor, id, "ASSET_DRAFT_CREATED", "Draft created", null, 0L);
        Asset result = get(actor, id);
        record(actor.id(), operation, key, digest, 201, result, id, result.getVersion());
        return result;
    }

    @Transactional
    public AssetCopyResult copy(Actor actor, long sourceId, long expectedVersion, int quantity,
            String reason, String key) {
        String operation = "copyAsset";
        String digest = digest(operation, sourceId + ":" + expectedVersion + ":" + quantity + ":" + reason);
        AssetCopyResult replay = replay(actor.id(), operation, key, digest, AssetCopyResult.class);
        if (replay != null) { return replay; }
        if (quantity < 1 || quantity > 100) {
            throw AssetOperationException.invalid("ASSET_COPY_QUANTITY_INVALID", "Quantity must be 1 through 100.");
        }
        AssetLedgerRow source = visible(actor, sourceId, true);
        checkVersion(source, expectedVersion);
        if ("CANCELLED".equals(source.cardStage())) {
            throw AssetOperationException.conflict("ASSET_SOURCE_CANCELLED", "The source card was cancelled.");
        }
        validateReferences(source);
        Long categoryId = source.categoryId();
        List<AssetMasterDataPort.AllocatedAssetCode> codes = masterData.reserveAssetCodes(categoryId, quantity);
        List<Asset> created = new ArrayList<>();
        for (var code : codes) {
            AssetCreateRequest template = new AssetCreateRequest(source.name());
            template.setCategory(reference(categoryId, refRow(categoryId, "category")));
            template.setBrand(reference(source.brandId(),
                    refRow(source.brandId(), "brand")));
            template.setManufacturer(reference(source.manufacturerId(),
                    refRow(source.manufacturerId(), "manufacturer")));
            template.setModel(source.model());
            template.setUnit(source.unit());
            template.setExtensionValues(extensionValues(source));
            Map<String, Object> values = draftValues(actor, template, sourceId);
            values.put("code", code.code());
            assetRepository.insert(values);
            long id = ((Number) values.get("id")).longValue();
            masterData.markUsed(code.reservationId());
            issueTag(id, (Instant) values.get("now"));
            event(actor, id, "ASSET_DRAFT_COPIED", "Draft copied from " + sourceId, null, 0L);
            created.add(get(actor, id));
        }
        AssetCopyResult result = new AssetCopyResult(created);
        record(actor.id(), operation, key, digest, 201, result, created.size() == 1
                ? Long.parseLong(created.getFirst().getId()) : null, null);
        return result;
    }

    @Transactional
    public Asset cancel(Actor actor, long id, long expectedVersion, String reason, String key) {
        String operation = "cancelAsset";
        String digest = digest(operation, id + ":" + expectedVersion + ":" + reason);
        Asset replay = replay(actor.id(), operation, key, digest, Asset.class);
        if (replay != null) { return replay; }
        AssetLedgerRow row = visible(actor, id, true);
        checkVersion(row, expectedVersion);
        if (!"DRAFT".equals(row.cardStage())) {
            throw AssetOperationException.conflict("ASSET_NOT_DRAFT", "Only a draft can be cancelled.");
        }
        if (row.creatorAccountId() != actor.id()) {
            throw AssetOperationException.conflict("ASSET_NOT_CREATOR", "Only the creator can cancel the draft.");
        }
        if (assetRepository.activeLock(id) != 0) {
            throw AssetOperationException.conflict("ASSET_DRAFT_LOCKED", "The asset has an active business lock.");
        }
        required(reason, 500, "ASSET_CANCEL_REASON_REQUIRED");
        if (assetRepository.cancel(id, expectedVersion, reason.strip(), actor.id(), now()) != 1) {
            throw versionConflict();
        }
        event(actor, id, "ASSET_DRAFT_CANCELLED", "Draft cancelled", expectedVersion, expectedVersion + 1);
        Asset result = get(actor, id);
        record(actor.id(), operation, key, digest, 200, result, id, result.getVersion());
        return result;
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public PageAssetTimelineEvent timeline(Actor actor, long id, int page, int pageSize) {
        visible(actor, id, false);
        List<AssetTimelineEvent> events = assetRepository.timeline(id, pageSize, (page - 1) * pageSize)
                .stream().map(row -> new AssetTimelineEvent(
                        Long.toString(number(row, "id")), text(row, "event_type"),
                        instant(row, "occurred_at").atOffset(ZoneOffset.UTC),
                        json.readTree(text(row, "summary_json")).path("summary").asText(),
                        text(row, "business_type"), Long.toString(number(row, "business_id"))))
                .toList();
        return new PageAssetTimelineEvent(page, pageSize, assetRepository.timelineCount(id), events);
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public AssetTag tag(Actor actor, long id) {
        AssetLedgerRow row = visible(actor, id, false);
        Map<String, Object> tag = assetRepository.tag(id);
        if (tag == null) { throw AssetOperationException.notFound(); }
        String token = codec.decrypt((byte[]) tag.get("token_ciphertext"));
        return new AssetTag(enterpriseName, row.name(), row.assetCode(), token, token);
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public AssetQrAccessResult resolve(Actor actor, String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            throw AssetOperationException.notFound();
        }
        Long id = assetRepository.assetIdByTokenHash(codec.hash(token));
        if (id == null) { throw AssetOperationException.notFound(); }
        Asset asset = get(actor, id);
        return new AssetQrAccessResult(asset.getAssetCode(), asset.getName(),
                asset.getLifecycle(), asset.getException(), asset.getCardStage());
    }

    @Transactional
    public TagPlacement confirmTagPlacement(Actor actor, long id, long expectedVersion, String token, String key) {
        String operation = "confirmAssetTagPlacement";
        String hash = codec.hash(token);
        String digest = digest(operation, id + ":" + expectedVersion + ":" + hash);
        AssetLedgerRow asset = visible(actor, id, true);
        var prior = replay(actor.id(), operation, key, digest, TagPlacement.class);
        if (prior != null) { return prior; }
        checkVersion(asset, expectedVersion);
        if (!"ACTIVE".equals(asset.cardStage()) || List.of("WAITING_INBOUND", "SCRAPPED")
                .contains(asset.lifecycleStatus())) {
            throw AssetOperationException.conflict("ASSET_TAG_NOT_ELIGIBLE",
                    "The asset is not eligible for placement.");
        }
        var tag = assetRepository.tag(id);
        if (tag == null || !hash.equals(text(tag, "token_hash"))) {
            throw AssetOperationException.conflict("ASSET_TAG_NOT_CURRENT",
                    "The scanned tag is not the current asset tag.");
        }
        long tagVersion = number(tag, "tag_version");
        var issuedAt = instant(tag, "issued_at");
        var placement = assetRepository.tagPlacement(id, tagVersion, issuedAt);
        Instant confirmedAt;
        if (placement == null) {
            confirmedAt = now();
            assetRepository.addTagPlacement(id, tagVersion, issuedAt, actor.id(), confirmedAt);
            event(actor, id, "ASSET_TAG_PLACEMENT_CONFIRMED", "Current QR tag placement confirmed",
                    expectedVersion, expectedVersion);
        } else {
            confirmedAt = instant(placement, "confirmed_at");
        }
        var result = new TagPlacement(Long.toString(id), tagVersion, confirmedAt);
        record(actor.id(), operation, key, digest, 200, result, id, expectedVersion);
        return result;
    }

    record TagPlacement(String assetId, long tagVersion, Instant confirmedAt) {}

    @Transactional
    public AssetTagReplacementResult replaceTag(Actor actor, long id, long expectedVersion,
            String reason, String key) {
        String operation = "replaceAssetTag";
        String digest = digest(operation, id + ":" + expectedVersion + ":" + reason);
        AssetTagReplacementResult replay = replay(actor.id(), operation, key, digest,
                AssetTagReplacementResult.class);
        if (replay != null) { return replay; }
        AssetLedgerRow asset = visible(actor, id, true);
        checkVersion(asset, expectedVersion);
        if (!"ACTIVE".equals(asset.cardStage())) {
            throw AssetOperationException.conflict("ASSET_TAG_NOT_PRINTABLE",
                    "Only published assets have printable tags.");
        }
        required(reason, 500, "ASSET_TAG_REASON_REQUIRED");
        Map<String, Object> old = assetRepository.tag(id);
        if (old == null) { throw AssetOperationException.notFound(); }
        Instant timestamp = now();
        String token = codec.token();
        assetRepository.archiveTag(id, text(old, "token_hash"), instant(old, "issued_at"), timestamp,
                reason.strip());
        if (assetRepository.rotateTag(id, number(old, "tag_version"), codec.encrypt(token),
                codec.hash(token), timestamp) != 1
                || assetRepository.touch(id, expectedVersion, actor.id(), timestamp) != 1) {
            throw versionConflict();
        }
        event(actor, id, "ASSET_TAG_REPLACED", "Tag replaced", expectedVersion, expectedVersion + 1);
        AssetTagReplacementResult result = new AssetTagReplacementResult(tag(actor, id),
                expectedVersion + 1);
        record(actor.id(), operation, key, digest, 200, result, id, expectedVersion + 1);
        return result;
    }

    @Transactional
    public AssetTagPrintJob reprint(Actor actor, long id, long expectedVersion,
            String reason, String key) {
        String operation = "reprintAssetTag";
        String digest = digest(operation, id + ":" + expectedVersion + ":" + reason);
        AssetTagPrintJob replay = replay(actor.id(), operation, key, digest, AssetTagPrintJob.class);
        if (replay != null) { return replay; }
        AssetLedgerRow asset = printable(actor, id, expectedVersion);
        long jobId = createPrintJob(actor.id(), List.of(asset), "SINGLE");
        AssetTagPrintJob result = new AssetTagPrintJob(Long.toString(jobId),
                AssetTagPrintJobStatus.COMPLETED, asset.assetCode());
        result.setTag(tag(actor, id));
        event(actor, id, "ASSET_TAG_REPRINT_REQUESTED", "Tag reprinted", expectedVersion, expectedVersion);
        record(actor.id(), operation, key, digest, 202, result, id, expectedVersion);
        return result;
    }

    @Transactional
    public AssetTagBatchPrintJob batchPrint(Actor actor, AssetTagBatchPrintRequest request, String key) {
        String operation = "batchPrintAssetTags";
        String digest = digest(operation, json.writeValueAsString(request));
        AssetTagBatchPrintJob replay = replay(actor.id(), operation, key, digest,
                AssetTagBatchPrintJob.class);
        if (replay != null) { return replay; }
        if (request.getAssets() == null || request.getAssets().isEmpty()
                || request.getAssets().size() > 100) {
            throw AssetOperationException.invalid("ASSET_TAG_BATCH_INVALID", "Select 1 through 100 assets.");
        }
        List<AssetLedgerRow> assets = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (var selection : request.getAssets()) {
            long id = parseId(selection.getAssetId());
            if (!seen.add(id)) {
                throw AssetOperationException.invalid("ASSET_TAG_BATCH_INVALID", "An asset was selected twice.");
            }
            assets.add(printable(actor, id, selection.getVersion()));
        }
        long jobId = createPrintJob(actor.id(), assets, "BATCH");
        List<AssetTagBatchPrintItem> items = assets.stream().map(asset -> {
            long id = asset.id();
            AssetTagBatchPrintItem item = new AssetTagBatchPrintItem(Long.toString(id),
                    asset.assetCode());
            item.setTag(tag(actor, id));
            long version = asset.version();
            event(actor, id, "ASSET_TAG_BATCH_PRINT_REQUESTED", "Tag printed in batch", version, version);
            return item;
        }).toList();
        AssetTagBatchPrintJob result = new AssetTagBatchPrintJob(Long.toString(jobId),
                AssetTagPrintJobStatus.COMPLETED, items);
        record(actor.id(), operation, key, digest, 202, result, null, null);
        return result;
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public AssetTagPrintJobResult printJob(Actor actor, long id) {
        Map<String, Object> job = assetRepository.printJob(id, actor.id());
        if (job == null) { throw AssetOperationException.notFound(); }
        List<Map<String, Object>> rows = assetRepository.printItems(id);
        if ("SINGLE".equals(text(job, "job_type"))) {
            Map<String, Object> item = rows.getFirst();
            visible(actor, number(item, "asset_id"), false);
            AssetTagPrintJob result = new AssetTagPrintJob(Long.toString(id),
                    AssetTagPrintJobStatus.valueOf(text(job, "job_status")),
                    text(item, "asset_code_snapshot"));
            result.setTag(printTag(item));
            return result;
        }
        List<AssetTagBatchPrintItem> items = rows.stream().map(row -> {
            long assetId = number(row, "asset_id");
            visible(actor, assetId, false);
            AssetTagBatchPrintItem item = new AssetTagBatchPrintItem(Long.toString(assetId),
                    text(row, "asset_code_snapshot"));
            item.setTag(printTag(row));
            return item;
        }).toList();
        return new AssetTagBatchPrintJob(Long.toString(id),
                AssetTagPrintJobStatus.valueOf(text(job, "job_status")), items);
    }

    private AssetTag printTag(Map<String, Object> item) {
        String token = codec.decrypt((byte[]) item.get("token_ciphertext_snapshot"));
        return new AssetTag(enterpriseName, text(item, "asset_name_snapshot"),
                text(item, "asset_code_snapshot"), token, token);
    }

    private AssetLedgerRow printable(Actor actor, long id, long expectedVersion) {
        AssetLedgerRow asset = visible(actor, id, true);
        if (asset.version() != expectedVersion) {
            throw AssetOperationException.conflict("ASSET_TAG_VERSION_CONFLICT", "The asset version changed.");
        }
        if (!"ACTIVE".equals(asset.cardStage())) {
            throw AssetOperationException.conflict("ASSET_TAG_NOT_PRINTABLE", "The asset is not published.");
        }
        return asset;
    }

    private long createPrintJob(long actorId, List<AssetLedgerRow> assets, String jobType) {
        Map<String, Object> values = new HashMap<>();
        values.put("actorId", actorId);
        values.put("jobType", jobType);
        values.put("now", now());
        assetRepository.insertPrintJob(values);
        long id = ((Number) values.get("id")).longValue();
        for (AssetLedgerRow asset : assets) {
            Map<String, Object> tag = assetRepository.tag(asset.id());
            if (tag == null) { throw AssetOperationException.notFound(); }
            assetRepository.insertPrintItem(id, asset.id(), asset.version(),
                    number(tag, "tag_version"), asset.assetCode(),
                    asset.name(), (byte[]) tag.get("token_ciphertext"));
        }
        return id;
    }

    private Map<String, Object> draftValues(Actor actor, AssetCreateRequest request, Long sourceId) {
        Map<String, Object> values = new HashMap<>();
        values.put("name", required(request.getName(), 256, "ASSET_NAME_REQUIRED"));
        putReference(values, "categoryId", request.getCategory(), "category");
        putReference(values, "organizationId", request.getOrganization(), "organization");
        putReference(values, "warehouseId", request.getPlannedInboundWarehouse(), "warehouse");
        putReference(values, "locationId", request.getPlannedInboundLocation(), "location");
        putReference(values, "brandId", request.getBrand(), "brand");
        putReference(values, "manufacturerId", request.getManufacturer(), "manufacturer");
        Long warehouse = (Long) values.get("warehouseId");
        Long location = (Long) values.get("locationId");
        Map<String, Object> locationRow = location == null ? null : assetRepository.location(location);
        if (location != null && (locationRow == null || warehouse == null
                || number(locationRow, "warehouse_id") != warehouse)) {
            throw AssetOperationException.conflict("ASSET_MASTER_DATA_DISABLED",
                    "The planned location is outside its warehouse.");
        }
        values.put("model", optional(request.getModel(), 128));
        values.put("unit", optional(request.getUnit(), 32));
        values.put("serial", optional(request.getSerialNumber(), 128));
        values.put("serialNormalized", values.get("serial") == null ? null
                : ((String) values.get("serial")).toUpperCase(Locale.ROOT));
        values.put("acquisitionDate", request.getAcquisitionDate());
        values.put("warrantyDate", request.getWarrantyExpiryDate());
        values.put("provider", optional(request.getServiceProvider(), 256));
        values.put("contact", optional(request.getServiceContact(), 128));
        values.put("phoneCiphertext", codec.encrypt(optional(request.getServicePhone(), 32)));
        values.put("source", optional(request.getSource(), 128));
        values.put("notes", optional(request.getNotes(), 2000));
        Map<String, Object> extensions = request.getExtensionValues();
        validateExtensions((Long) values.get("categoryId"), extensions);
        values.put("extensionJson", extensions == null || extensions.isEmpty()
                ? null : json.writeValueAsString(extensions));
        if (request.getAttachments() != null && !request.getAttachments().isEmpty()) {
            throw AssetOperationException.invalid("ASSET_ATTACHMENT_UNAVAILABLE",
                    "Attachments require the D6-09 storage adapter.");
        }
        Instant timestamp = now();
        values.put("now", timestamp);
        values.put("businessDate", LocalDate.ofInstant(timestamp, masterData.currentZone()));
        values.put("parameterId", masterData.currentParameterVersionId());
        values.put("actorId", actor.id());
        values.put("username", actor.username());
        values.put("sourceAssetId", sourceId);
        return values;
    }

    private void validateExtensions(Long categoryId, Map<String, Object> extensions) {
        if (extensions == null || extensions.isEmpty()) { return; }
        if (categoryId == null) {
            throw AssetOperationException.invalid("ASSET_EXTENSION_INVALID",
                    "A category is required for extension values.");
        }
        String templateJson = assetRepository.categoryTemplate(categoryId);
        JsonNode template = json.readTree(templateJson == null ? "[]" : templateJson);
        if (!template.isArray() || extensions.size() > template.size()) {
            throw AssetOperationException.invalid("ASSET_EXTENSION_INVALID",
                    "Extension fields do not match the category.");
        }
        for (var field : extensions.entrySet()) {
            JsonNode definition = null;
            for (JsonNode candidate : template) {
                if (field.getKey().equals(candidate.path("key").asText())) {
                    definition = candidate;
                    break;
                }
            }
            if (definition == null || field.getValue() == null) {
                throw AssetOperationException.invalid("ASSET_EXTENSION_INVALID", "An extension field is unknown.");
            }
            String type = definition.path("type").asText();
            Object value = field.getValue();
            boolean valid = switch (type) {
                case "TEXT" -> value instanceof String;
                case "NUMBER" -> value instanceof Number;
                case "BOOLEAN" -> value instanceof Boolean;
                case "DATE" -> value instanceof String text && text.matches("\\d{4}-\\d{2}-\\d{2}");
                default -> false;
            };
            if (!valid) {
                throw AssetOperationException.invalid("ASSET_EXTENSION_INVALID",
                        "An extension field has the wrong type.");
            }
        }
    }

    private void validateReferences(AssetLedgerRow source) {
        if (source.categoryId() != null) { assertReference(refRow(source.categoryId(), "category"), null); }
        if (source.brandId() != null) { assertReference(refRow(source.brandId(), "brand"), null); }
        if (source.manufacturerId() != null) {
            assertReference(refRow(source.manufacturerId(), "manufacturer"), null);
        }
    }

    private void putReference(Map<String, Object> target, String field,
            CatalogReference reference, String kind) {
        if (reference == null) {
            target.put(field, null);
            return;
        }
        long id = parseId(reference.getId());
        assertReference(refRow(id, kind), reference.getVersion());
        target.put(field, id);
    }

    private void putReference(Map<String, Object> target, String field,
            OrganizationReference reference, String kind) {
        if (reference == null) {
            target.put(field, null);
            return;
        }
        long id = parseId(reference.getId());
        assertReference(refRow(id, kind), reference.getVersion());
        target.put(field, id);
    }

    private Map<String, Object> refRow(Long id, String kind) {
        if (id == null) { return null; }
        return switch (kind) {
            case "category" -> assetRepository.category(id);
            case "organization" -> assetRepository.organization(id);
            case "warehouse" -> assetRepository.warehouse(id);
            case "location" -> assetRepository.location(id);
            case "brand" -> assetRepository.brand(id);
            case "manufacturer" -> assetRepository.manufacturer(id);
            default -> throw new IllegalArgumentException("Unknown reference kind");
        };
    }

    private AssetReferenceRow refViewRow(Long id, String kind) {
        if (id == null) { return null; }
        return switch (kind) {
            case "category" -> assetRepository.categoryView(id);
            case "organization" -> assetRepository.organizationView(id);
            case "warehouse" -> assetRepository.warehouseView(id);
            case "location" -> assetRepository.locationView(id);
            case "brand" -> assetRepository.brandView(id);
            case "manufacturer" -> assetRepository.manufacturerView(id);
            case "employee" -> assetRepository.employee(id);
            default -> throw new IllegalArgumentException("Unknown reference kind");
        };
    }

    private Map<String, Map<Long, AssetReferenceRow>> listReferences(List<AssetLedgerRow> rows) {
        Map<String, Set<Long>> ids = new HashMap<>();
        for (var row : rows) {
            collectReference(ids, "category", row.categoryId());
            collectReference(ids, "organization", row.owningOrganizationId(), row.usingOrganizationId());
            collectReference(ids, "warehouse", row.plannedInboundWarehouseId(), row.storageWarehouseId());
            collectReference(ids, "location", row.plannedInboundLocationId(), row.currentLocationId());
            collectReference(ids, "brand", row.brandId());
            collectReference(ids, "manufacturer", row.manufacturerId());
            collectReference(ids, "employee", row.responsibleEmployeeId(), row.departmentResponsibleEmployeeId());
        }
        Map<String, Map<Long, AssetReferenceRow>> result = new HashMap<>();
        for (var entry : ids.entrySet()) {
            Map<Long, AssetReferenceRow> byId = new HashMap<>();
            for (var value : assetRepository.referenceViews(entry.getKey(), List.copyOf(entry.getValue()))) {
                byId.put(value.id(), value);
            }
            result.put(entry.getKey(), byId);
        }
        return result;
    }

    private void collectReference(Map<String, Set<Long>> ids, String kind,
            Long... references) {
        for (Long id : references) {
            if (id != null) { ids.computeIfAbsent(kind, ignored -> new HashSet<>()).add(id); }
        }
    }

    private void assertReference(Map<String, Object> row, Long expectedVersion) {
        if (row == null || !"ACTIVE".equals(text(row, "status"))) {
            throw AssetOperationException.conflict("ASSET_MASTER_DATA_DISABLED", "A referenced record is unavailable.");
        }
        if (expectedVersion != null && number(row, "version") != expectedVersion) {
            throw AssetOperationException.conflict("ASSET_REFERENCE_VERSION_CONFLICT", "A reference version changed.");
        }
    }

    private AssetLedgerRow visible(Actor actor, long id, boolean lock) {
        AssetLedgerRow row = lock ? assetRepository.lock(id) : assetRepository.find(id);
        if (row == null || (("DRAFT".equals(row.cardStage())
                || "CANCELLED".equals(row.cardStage()))
                && row.creatorAccountId() != actor.id())) {
            throw AssetOperationException.notFound();
        }
        return row;
    }

    private Asset toAsset(AssetLedgerRow row) {
        return toAsset(row, this::refViewRow);
    }

    @FunctionalInterface
    private interface ReferenceLookup {
        AssetReferenceRow get(Long id, String kind);
    }

    private Asset toAsset(AssetLedgerRow row, ReferenceLookup references) {
        Asset result = new Asset(Long.toString(row.id()), row.assetCode(),
                row.name(), AssetLifecycle.valueOf(row.lifecycleStatus()),
                AssetException.valueOf(row.exceptionStatus()),
                AssetCardStage.valueOf(row.cardStage()), row.version(),
                row.createdBusinessDate(), row.createdAt().atOffset(ZoneOffset.UTC),
                Long.toString(row.parameterVersionId()));
        Long category = row.categoryId();
        Long org = row.owningOrganizationId();
        result.setCategory(catalogReference(references.get(category, "category")));
        if (org != null) { result.setOrganization(new OrganizationReference(org.toString(),
                references.get(org, "organization").version())); }
        result.setPlannedInboundWarehouse(catalogReference(references.get(row.plannedInboundWarehouseId(), "warehouse")));
        result.setPlannedInboundLocation(catalogReference(references.get(row.plannedInboundLocationId(), "location")));
        result.setBrand(catalogReference(references.get(row.brandId(), "brand")));
        result.setManufacturer(catalogReference(references.get(row.manufacturerId(), "manufacturer")));
        result.setModel(row.model());
        result.setUnit(row.unit());
        result.setSerialNumber(row.serialNumber());
        result.setAcquisitionDate(row.acquisitionDate());
        result.setWarrantyExpiryDate(row.warrantyExpiryDate());
        result.setServiceProvider(row.serviceProvider());
        result.setServiceContact(row.serviceContact());
        result.setSource(row.sourceText());
        result.setNotes(row.notes());
        result.setExtensionValues(extensionValues(row));
        result.setCreator(new AssetCreatorReference(Long.toString(row.creatorAccountId()),
                row.creatorUsernameSnapshot()));
        String custody = row.custodyType();
        Long currentLocation = row.currentLocationId();
        if ("STORAGE".equals(custody)) {
            Long storage = row.storageWarehouseId();
            result.setCurrentCustody(new AssetCustodySummaryOneOf(
                    AssetCustodySummaryOneOf.CustodyTypeEnum.STORAGE,
                    catalogReference(references.get(storage, "warehouse")),
                    catalogReference(references.get(currentLocation, "location"))));
        } else if ("PERSONAL".equals(custody)) {
            Long using = row.usingOrganizationId();
            Long employee = row.responsibleEmployeeId();
            result.setUsageMode(UsageMode.PERSONAL);
            result.setCurrentCustody(new AssetCustodySummaryOneOf1(
                    AssetCustodySummaryOneOf1.CustodyTypeEnum.PERSONAL,
                    organizationReference(using, references), employeeReference(employee, references),
                    catalogReference(references.get(currentLocation, "location"))));
        } else if ("SHARED".equals(custody)) {
            Long using = row.usingOrganizationId();
            Long employee = row.departmentResponsibleEmployeeId();
            result.setUsageMode(UsageMode.SHARED);
            result.setCurrentCustody(new AssetCustodySummaryOneOf2(
                    AssetCustodySummaryOneOf2.CustodyTypeEnum.SHARED,
                    organizationReference(using, references), employeeReference(employee, references),
                    catalogReference(references.get(currentLocation, "location"))));
        }
        if (row.physicalDestinationJson() != null) {
            result.setPhysicalDestination(json.readValue(row.physicalDestinationJson(),
                    com.fams.product.contract.model.AssetPhysicalDestination.class));
        }
        result.setInboundBusinessDate(row.inboundBusinessDate());
        result.setLastInventoryBusinessDate(row.lastInventoryBusinessDate());
        return result;
    }

    private OrganizationReference organizationReference(Long id, ReferenceLookup references) {
        return id == null ? null : new OrganizationReference(id.toString(),
                references.get(id, "organization").version());
    }

    private EmployeeReference employeeReference(Long id, ReferenceLookup references) {
        return id == null ? null : new EmployeeReference(id.toString(),
                references.get(id, "employee").version());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> extensionValues(AssetLedgerRow row) {
        String content = row.extensionValuesJson();
        if (content == null) { return Map.of(); }
        return json.readValue(content, Map.class);
    }

    private CatalogReference catalogReference(AssetReferenceRow row) {
        return row == null ? null : new CatalogReference(Long.toString(row.id()), row.version());
    }

    private CatalogReference reference(Long id, Map<String, Object> row) {
        return id == null || row == null ? null
                : new CatalogReference(id.toString(), number(row, "version"));
    }

    private void issueTag(long id, Instant timestamp) {
        String token = codec.token();
        assetRepository.insertTag(id, codec.encrypt(token), codec.hash(token), timestamp);
    }

    private void event(Actor actor, long assetId, String event, String summary,
            Long beforeVersion, Long afterVersion) {
        Instant timestamp = now();
        assetRepository.event(assetId, event, timestamp,
                json.writeValueAsString(Map.of("summary", summary)), actor.id());
        Map<String, Object> detail = new HashMap<>();
        detail.put("assetId", assetId);
        detail.put("role", actor.role());
        detail.put("beforeVersion", beforeVersion);
        detail.put("afterVersion", afterVersion);
        detail.put("summary", summary);
        assetRepository.audit(actor.id(), event, actor.requestId(), timestamp,
                json.writeValueAsString(detail));
    }

    private <T> T replay(long actorId, String operation, String key, String digest, Class<T> type) {
        Map<String, Object> prior = assetRepository.replay(actorId, operation, key, now());
        if (prior == null) { return null; }
        if (!digest.equals(text(prior, "payload_sha256"))) {
            throw AssetOperationException.conflict("ASSET_IDEMPOTENCY_CONFLICT", "The key has another payload.");
        }
        return json.readValue(text(prior, "response_body_json"), type);
    }

    private void record(long actorId, String operation, String key, String digest,
            int status, Object response, Long id, Long version) {
        Instant timestamp = now();
        assetRepository.record(actorId, operation, key, digest, status, json.writeValueAsString(response),
                id, version, timestamp, timestamp.plus(24, ChronoUnit.HOURS));
    }

    private String digest(String operation, String payload) { return codec.hash(operation + ":" + payload); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MILLIS); }
    private long parseId(String id) {
        try {
            long value = Long.parseLong(id);
            if (value > 0) { return value; }
        } catch (NumberFormatException ignored) { }
        throw AssetOperationException.notFound();
    }
    private String required(String value, int max, String code) {
        if (value == null || value.isBlank() || value.strip().length() > max) {
            throw AssetOperationException.invalid(code, "A required value is invalid."); }
        return value.strip();
    }
    private String optional(String value, int max) {
        if (value == null || value.isBlank()) { return null; }
        if (value.strip().length() > max) {
            throw AssetOperationException.invalid("ASSET_FIELD_INVALID", "A field is too long."); }
        return value.strip();
    }
    private void checkVersion(AssetLedgerRow row, long version) {
        if (row.version() != version) { throw versionConflict(); }
    }
    private AssetOperationException versionConflict() {
        return AssetOperationException.conflict("ASSET_VERSION_CONFLICT", "The asset version changed.");
    }
    private String text(Map<String, Object> row, String key) {
        if (row == null || row.get(key) == null) { return null; }
        return row.get(key).toString();
    }
    private long number(Map<String, Object> row, String key) { return ((Number) row.get(key)).longValue(); }
    private Instant instant(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value instanceof Instant instant) { return instant; }
        if (value instanceof Timestamp timestamp) { return timestamp.toInstant(); }
        if (value instanceof java.time.LocalDateTime dateTime) { return dateTime.toInstant(ZoneOffset.UTC); }
        return Instant.parse(value.toString());
    }
}
