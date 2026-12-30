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

import com.fams.product.contract.model.Manufacturer;
import com.fams.product.contract.model.ManufacturerActiveReference;
import com.fams.product.contract.model.ManufacturerActiveReferencePage;
import com.fams.product.contract.model.ManufacturerCreateRequest;
import com.fams.product.contract.model.ManufacturerUpdateRequest;
import com.fams.product.contract.model.PageManufacturer;
import com.fams.product.contract.model.ReferenceStatus;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Profile("fams-product")
@Service
class ManufacturerService {

    private final ManufacturerRepository manufacturerRepository;
    private final CatalogWrites writes;
    private final MasterDataFingerprint fingerprint;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    ManufacturerService(
            ManufacturerRepository manufacturerRepository,
            CatalogWrites writes,
            MasterDataFingerprint fingerprint,
            ObjectMapper objectMapper,
            Clock authClock) {
        this.manufacturerRepository = manufacturerRepository;
        this.writes = writes;
        this.fingerprint = fingerprint;
        this.objectMapper = objectMapper;
        this.clock = authClock;
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public PageManufacturer list(int page, int pageSize) {
        List<Manufacturer> items = manufacturerRepository.list((page - 1) * pageSize, pageSize).stream()
                .map(this::toManufacturer).toList();
        return new PageManufacturer(page, pageSize, manufacturerRepository.count(), items);
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public ManufacturerActiveReferencePage listActive(int page, int pageSize) {
        List<ManufacturerActiveReference> items = manufacturerRepository
                .listActive((page - 1) * pageSize, pageSize).stream()
                .map(row -> new ManufacturerActiveReference(
                        Long.toString(row.id()), row.code(), row.name(), row.version()))
                .toList();
        return new ManufacturerActiveReferencePage(page, pageSize, manufacturerRepository.countActive(), items);
    }

    Manufacturer get(long id) {
        return toManufacturer(require(id));
    }

    @Transactional
    public Manufacturer create(
            long actorId,
            ManufacturerCreateRequest request,
            String key,
            UUID requestId) {
        String operation = "createManufacturer";
        String digest = fingerprint.of(operation, objectMapper.writeValueAsString(request));
        Optional<Manufacturer> replay = writes.replay(actorId, operation, key, digest, Manufacturer.class);
        if (replay.isPresent()) {
            return replay.orElseThrow();
        }
        String code = required(request.getCode(), 64, "Manufacturer code");
        String name = required(request.getName(), 128, "Manufacturer name");
        assertCodeAvailable(code, null);
        Instant now = clock.instant();
        NewManufacturerRow row = new NewManufacturerRow(
                code, normalizeCode(code), name, optional(request.getDescription(), 500), actorId, now);
        requireOne(manufacturerRepository.insert(row));
        Manufacturer result = get(row.getId());
        writes.audit(actorId, requestId, "MANUFACTURER_CREATED", row.getId(), now);
        record(actorId, operation, key, digest, 201, result);
        return result;
    }

    @Transactional
    public Manufacturer update(
            long actorId,
            long id,
            long expectedVersion,
            ManufacturerUpdateRequest request,
            String key,
            UUID requestId) {
        String operation = "updateManufacturer";
        String digest = fingerprint.of(operation, Long.toString(id), Long.toString(expectedVersion),
                objectMapper.writeValueAsString(request));
        Optional<Manufacturer> replay = writes.replay(actorId, operation, key, digest, Manufacturer.class);
        if (replay.isPresent()) {
            return replay.orElseThrow();
        }
        ManufacturerRow current = requireVersion(require(id), expectedVersion);
        String code = request.getCode() == null ? current.code()
                : required(request.getCode(), 64, "Manufacturer code");
        String name = request.getName() == null ? current.name()
                : required(request.getName(), 128, "Manufacturer name");
        String description = request.getDescription() == null ? current.description()
                : optional(request.getDescription(), 500);
        assertCodeAvailable(code, id);
        Instant now = clock.instant();
        requireOne(manufacturerRepository.update(id, expectedVersion, code, normalizeCode(code),
                name, description, actorId, now));
        Manufacturer result = get(id);
        writes.audit(actorId, requestId, "MANUFACTURER_UPDATED", id, now);
        record(actorId, operation, key, digest, 200, result);
        return result;
    }

    @Transactional
    public Manufacturer changeStatus(
            long actorId,
            long id,
            long expectedVersion,
            boolean enabled,
            String reason,
            String key,
            UUID requestId) {
        String operation = enabled ? "enableManufacturer" : "disableManufacturer";
        String digest = fingerprint.of(operation, Long.toString(id), Long.toString(expectedVersion), reason);
        Optional<Manufacturer> replay = writes.replay(actorId, operation, key, digest, Manufacturer.class);
        if (replay.isPresent()) {
            return replay.orElseThrow();
        }
        required(reason, 500, "Reason");
        ManufacturerRow current = requireVersion(require(id), expectedVersion);
        String status = enabled ? "ACTIVE" : "DISABLED";
        if (status.equals(current.status())) {
            throw new MasterDataOperationException(
                    enabled ? "MANUFACTURER_ALREADY_ENABLED" : "MANUFACTURER_ALREADY_DISABLED",
                    "The manufacturer already has the requested status.", 409);
        }
        Instant now = clock.instant();
        requireOne(manufacturerRepository.changeStatus(id, expectedVersion, status, actorId, now));
        Manufacturer result = get(id);
        writes.audit(actorId, requestId, enabled ? "MANUFACTURER_ENABLED" : "MANUFACTURER_DISABLED", id, now);
        record(actorId, operation, key, digest, 200, result);
        return result;
    }

    private ManufacturerRow require(long id) {
        ManufacturerRow row = manufacturerRepository.find(id);
        if (row == null) {
            throw MasterDataOperationException.notFound("The manufacturer");
        }
        return row;
    }

    private ManufacturerRow requireVersion(ManufacturerRow row, long expectedVersion) {
        if (row.version() != expectedVersion) {
            throw MasterDataOperationException.versionConflict();
        }
        return row;
    }

    private void assertCodeAvailable(String code, Long currentId) {
        ManufacturerRow existing = manufacturerRepository.findByCode(normalizeCode(code));
        if (existing != null && (currentId == null || existing.id() != currentId)) {
            throw new MasterDataOperationException(
                    "MANUFACTURER_CODE_CONFLICT", "The manufacturer code is already in use.", 409);
        }
    }

    private void record(
            long actorId, String operation, String key, String digest, int status, Manufacturer result) {
        writes.record(actorId, operation, key, digest, status, result,
                new CatalogWrites.Target("MANUFACTURER", result.getId(), result.getVersion()));
    }

    private Manufacturer toManufacturer(ManufacturerRow row) {
        Manufacturer result = new Manufacturer(
                Long.toString(row.id()), row.code(), row.name(),
                ReferenceStatus.valueOf(row.status()), row.version());
        result.setDescription(row.description());
        return result;
    }
}
