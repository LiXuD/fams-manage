package com.fams.masterdata;

import static com.fams.masterdata.CatalogRules.normalizeCode;
import static com.fams.masterdata.CatalogRules.optional;
import static com.fams.masterdata.CatalogRules.requireOne;
import static com.fams.masterdata.CatalogRules.required;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.fams.product.contract.model.Warehouse;
import com.fams.product.contract.model.WarehouseActiveReference;
import com.fams.product.contract.model.WarehouseActiveReferencePage;
import com.fams.product.contract.model.WarehouseCreateRequest;
import com.fams.product.contract.model.WarehouseUpdateRequest;
import com.fams.product.contract.model.PageWarehouse;
import com.fams.product.contract.model.ReferenceStatus;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Profile("fams-product")
@Service
class WarehouseService {

    private final WarehouseRepository warehouseRepository;
    private final CatalogWrites writes;
    private final MasterDataFingerprint fingerprint;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    WarehouseService(
            WarehouseRepository warehouseRepository,
            CatalogWrites writes,
            MasterDataFingerprint fingerprint,
            ObjectMapper objectMapper,
            Clock authClock) {
        this.warehouseRepository = warehouseRepository;
        this.writes = writes;
        this.fingerprint = fingerprint;
        this.objectMapper = objectMapper;
        this.clock = authClock;
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public PageWarehouse list(int page, int pageSize) {
        List<Warehouse> items = warehouseRepository.list((page - 1) * pageSize, pageSize).stream()
                .map(this::toWarehouse).toList();
        return new PageWarehouse(page, pageSize, warehouseRepository.count(), items);
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public WarehouseActiveReferencePage listActive(int page, int pageSize) {
        List<WarehouseActiveReference> items = warehouseRepository
                .listActive((page - 1) * pageSize, pageSize).stream()
                .map(row -> new WarehouseActiveReference(
                        Long.toString(row.id()), row.code(), row.name(), row.version()))
                .toList();
        return new WarehouseActiveReferencePage(page, pageSize, warehouseRepository.countActive(), items);
    }

    Warehouse get(long id) {
        return toWarehouse(require(id));
    }

    @Transactional
    public Warehouse create(
            long actorId,
            WarehouseCreateRequest request,
            String key,
            UUID requestId) {
        String operation = "createWarehouse";
        String digest = fingerprint.of(operation, objectMapper.writeValueAsString(request));
        Optional<Warehouse> replay = writes.replay(actorId, operation, key, digest, Warehouse.class);
        if (replay.isPresent()) {
            return replay.orElseThrow();
        }
        String code = required(request.getCode(), 64, "Warehouse code");
        String name = required(request.getName(), 128, "Warehouse name");
        assertCodeAvailable(code, null);
        Instant now = clock.instant();
        NewWarehouseRow row = new NewWarehouseRow(
                code, normalizeCode(code), name, optional(request.getDescription(), 500), actorId, now);
        requireOne(warehouseRepository.insert(row));
        Warehouse result = get(row.getId());
        writes.audit(actorId, requestId, "WAREHOUSE_CREATED", row.getId(), now);
        record(actorId, operation, key, digest, 201, result);
        return result;
    }

    @Transactional
    public Warehouse update(
            long actorId,
            long id,
            long expectedVersion,
            WarehouseUpdateRequest request,
            String key,
            UUID requestId) {
        String operation = "updateWarehouse";
        String digest = fingerprint.of(operation, Long.toString(id), Long.toString(expectedVersion),
                objectMapper.writeValueAsString(request));
        Optional<Warehouse> replay = writes.replay(actorId, operation, key, digest, Warehouse.class);
        if (replay.isPresent()) {
            return replay.orElseThrow();
        }
        WarehouseRow current = requireVersion(requireForUpdate(id), expectedVersion);
        String code = request.getCode() == null ? current.code()
                : required(request.getCode(), 64, "Warehouse code");
        String name = request.getName() == null ? current.name()
                : required(request.getName(), 128, "Warehouse name");
        String description = request.getDescription() == null ? current.description()
                : optional(request.getDescription(), 500);
        assertCodeAvailable(code, id);
        Instant now = clock.instant();
        requireOne(warehouseRepository.update(id, expectedVersion, code, normalizeCode(code),
                name, description, actorId, now));
        Warehouse result = get(id);
        writes.audit(actorId, requestId, "WAREHOUSE_UPDATED", id, now);
        record(actorId, operation, key, digest, 200, result);
        return result;
    }

    @Transactional
    public Warehouse changeStatus(
            long actorId,
            long id,
            long expectedVersion,
            boolean enabled,
            String reason,
            String key,
            UUID requestId) {
        String operation = enabled ? "enableWarehouse" : "disableWarehouse";
        String digest = fingerprint.of(operation, Long.toString(id), Long.toString(expectedVersion), reason);
        Optional<Warehouse> replay = writes.replay(actorId, operation, key, digest, Warehouse.class);
        if (replay.isPresent()) {
            return replay.orElseThrow();
        }
        required(reason, 500, "Reason");
        WarehouseRow current = requireVersion(requireForUpdate(id), expectedVersion);
        String status = enabled ? "ACTIVE" : "DISABLED";
        if (status.equals(current.status())) {
            throw new MasterDataOperationException(
                    enabled ? "WAREHOUSE_ALREADY_ENABLED" : "WAREHOUSE_ALREADY_DISABLED",
                    "The warehouse already has the requested status.", 409);
        }
        if (!enabled && warehouseRepository.findActiveLocationIdForUpdate(id) != null) {
            throw new MasterDataOperationException("WAREHOUSE_HAS_OPEN_BUSINESS_REFERENCES",
                    "Active locations still reference this warehouse.", 409);
        }
        if (!enabled && warehouseRepository.findActiveAssetReferenceIdForUpdate(id) != null) {
            throw new MasterDataOperationException("WAREHOUSE_HAS_ACTIVE_ASSETS",
                    "Active assets reference this warehouse.", 409);
        }
        if (!enabled && warehouseRepository.findPlannedAssetReferenceIdForUpdate(id) != null) {
            throw new MasterDataOperationException("WAREHOUSE_HAS_OPEN_BUSINESS_REFERENCES",
                    "Pending asset targets reference this warehouse.", 409);
        }
        if (!enabled && warehouseRepository.findOpenInboundReferenceIdForUpdate(id) != null) {
            throw new MasterDataOperationException("WAREHOUSE_HAS_OPEN_INBOUND_REFERENCES",
                    "Open inbound items reference this warehouse.", 409);
        }
        Instant now = clock.instant();
        requireOne(warehouseRepository.changeStatus(id, expectedVersion, status, actorId, now));
        Warehouse result = get(id);
        writes.audit(actorId, requestId, enabled ? "WAREHOUSE_ENABLED" : "WAREHOUSE_DISABLED", id, now);
        record(actorId, operation, key, digest, 200, result);
        return result;
    }

    private WarehouseRow require(long id) {
        WarehouseRow row = warehouseRepository.find(id);
        if (row == null) {
            throw MasterDataOperationException.notFound("The warehouse");
        }
        return row;
    }

    private WarehouseRow requireForUpdate(long id) {
        WarehouseRow row = warehouseRepository.findForUpdate(id);
        if (row == null) {
            throw MasterDataOperationException.notFound("The warehouse");
        }
        return row;
    }

    private WarehouseRow requireVersion(WarehouseRow row, long expectedVersion) {
        if (row.version() != expectedVersion) {
            throw MasterDataOperationException.versionConflict();
        }
        return row;
    }

    private void assertCodeAvailable(String code, Long currentId) {
        WarehouseRow existing = warehouseRepository.findByCode(normalizeCode(code));
        if (existing != null && (currentId == null || existing.id() != currentId)) {
            throw new MasterDataOperationException(
                    "WAREHOUSE_CODE_CONFLICT", "The warehouse code is already in use.", 409);
        }
    }

    private void record(
            long actorId, String operation, String key, String digest, int status, Warehouse result) {
        writes.record(actorId, operation, key, digest, status, result,
                new CatalogWrites.Target("WAREHOUSE", result.getId(), result.getVersion()));
    }

    private Warehouse toWarehouse(WarehouseRow row) {
        Warehouse result = new Warehouse(
                Long.toString(row.id()), row.code(), row.name(),
                ReferenceStatus.valueOf(row.status()), row.version());
        result.setDescription(row.description());
        return result;
    }
}
