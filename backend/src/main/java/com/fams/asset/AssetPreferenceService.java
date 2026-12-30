package com.fams.asset;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.fams.auth.AssetActorContext.Actor;
import com.fams.product.contract.model.AssetFilterCriteria;
import com.fams.product.contract.model.AssetSavedFilter;
import com.fams.product.contract.model.AssetSavedFilterCreateRequest;
import com.fams.product.contract.model.AssetSavedFilterUpdateRequest;
import com.fams.product.contract.model.PageAssetSavedFilter;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Profile("fams-product")
@Service
class AssetPreferenceService {
    private final AssetRepository assetRepository;
    private final AssetSecretCodec codec;
    private final ObjectMapper json;
    private final Clock clock;

    AssetPreferenceService(AssetRepository assetRepository, AssetSecretCodec codec,
            ObjectMapper json, Clock authClock) {
        this.assetRepository = assetRepository;
        this.codec = codec;
        this.json = json;
        this.clock = authClock;
    }

    @Transactional(propagation = Propagation.REQUIRED, readOnly = true)
    public PageAssetSavedFilter list(Actor actor, int page, int pageSize) {
        return new PageAssetSavedFilter(page, pageSize, assetRepository.savedFilterCount(actor.id()),
                assetRepository.savedFilters(actor.id(), pageSize, (page - 1) * pageSize)
                        .stream().map(this::toFilter).toList());
    }

    @Transactional
    public AssetSavedFilter create(Actor actor, AssetSavedFilterCreateRequest request,
            String key, UUID requestId) {
        String operation = "createAssetSavedFilter";
        String digest = codec.hash(operation + json.writeValueAsString(request));
        AssetSavedFilter replay = replay(actor, operation, key, digest);
        if (replay != null) { return replay; }
        if (assetRepository.savedFilterCount(actor.id()) >= 20) {
            throw AssetOperationException.conflict("ASSET_SAVED_FILTER_LIMIT_REACHED",
                    "At most 20 personal filters are allowed.");
        }
        long id = assetRepository.insertSavedFilter(values(actor, request.getName(), request.getCriteria()));
        AssetSavedFilter result = toFilter(assetRepository.savedFilter(id, actor.id()));
        audit(actor, "ASSET_SAVED_FILTER_CREATED", requestId, result.getId());
        record(actor, operation, key, digest, result);
        return result;
    }

    @Transactional
    public AssetSavedFilter update(Actor actor, long id, long version,
            AssetSavedFilterUpdateRequest request, String key, UUID requestId) {
        String operation = "updateAssetSavedFilter";
        String digest = codec.hash(operation + id + ":" + version + json.writeValueAsString(request));
        AssetSavedFilter replay = replay(actor, operation, key, digest);
        if (replay != null) { return replay; }
        var existing = require(actor, id);
        if (existing.version() != version) { throw versionConflict(); }
        String name = request.getName() == null ? existing.name() : request.getName();
        AssetFilterCriteria criteria = request.getCriteria() == null
                ? json.readValue(existing.criteriaJson(), AssetFilterCriteria.class)
                : request.getCriteria();
        if (assetRepository.updateSavedFilter(id, version, values(actor, name, criteria)) != 1) {
            throw versionConflict();
        }
        AssetSavedFilter result = toFilter(assetRepository.savedFilter(id, actor.id()));
        audit(actor, "ASSET_SAVED_FILTER_UPDATED", requestId, result.getId());
        record(actor, operation, key, digest, result);
        return result;
    }

    @Transactional
    public void delete(Actor actor, long id, long version, String key, UUID requestId) {
        String operation = "deleteAssetSavedFilter";
        String digest = codec.hash(operation + id + ":" + version);
        var prior = assetRepository.replay(actor.id(), operation, key, now());
        if (prior != null) {
            if (!digest.equals(prior.payloadSha256())) { throw idempotencyConflict(); }
            return;
        }
        var existing = require(actor, id);
        if (existing.version() != version) { throw versionConflict(); }
        if (assetRepository.deleteSavedFilter(id, actor.id(), version) != 1) { throw versionConflict(); }
        audit(actor, "ASSET_SAVED_FILTER_DELETED", requestId, Long.toString(id));
        Instant timestamp = now();
        assetRepository.record(actor.id(), operation, key, digest, 204, "{}", null, null,
                timestamp, timestamp.plus(24, ChronoUnit.HOURS));
    }

    private AssetSavedFilterWrite values(Actor actor, String name, AssetFilterCriteria criteria) {
        // Generated DTOs may serialize every absent property as null. A false flag is still a criterion.
        String criteriaJson = json.writeValueAsString(criteria);
        if (name == null || name.isBlank() || name.strip().length() > 64
                || json.readTree(criteriaJson).valueStream().allMatch(JsonNode::isNull)) {
            throw AssetOperationException.invalid("ASSET_SAVED_FILTER_INVALID",
                    "A name and typed criteria are required.");
        }
        String stripped = name.strip();
        return new AssetSavedFilterWrite(actor.id(), stripped,
                Normalizer.normalize(stripped, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT),
                criteriaJson, now());
    }

    private AssetSavedFilterRow require(Actor actor, long id) {
        var result = assetRepository.savedFilter(id, actor.id());
        if (result == null) { throw AssetOperationException.notFound(); }
        return result;
    }

    private AssetSavedFilter toFilter(AssetSavedFilterRow row) {
        return new AssetSavedFilter(Long.toString(row.id()), Long.toString(row.ownerId()), row.name(),
                json.readValue(row.criteriaJson(), AssetFilterCriteria.class), row.version(),
                row.createdAt().atOffset(ZoneOffset.UTC), row.updatedAt().atOffset(ZoneOffset.UTC));
    }

    private AssetSavedFilter replay(Actor actor, String operation, String key, String digest) {
        var prior = assetRepository.replay(actor.id(), operation, key, now());
        if (prior == null) { return null; }
        if (!digest.equals(prior.payloadSha256())) { throw idempotencyConflict(); }
        return json.readValue(prior.responseBodyJson(), AssetSavedFilter.class);
    }

    private void record(Actor actor, String operation, String key, String digest,
            AssetSavedFilter result) {
        Instant timestamp = now();
        assetRepository.record(actor.id(), operation, key, digest, 200,
                json.writeValueAsString(result), Long.parseLong(result.getId()), result.getVersion(),
                timestamp, timestamp.plus(24, ChronoUnit.HOURS));
    }

    private void audit(Actor actor, String event, UUID requestId, String id) {
        assetRepository.audit(actor.id(), event, requestId.toString(), now(),
                json.writeValueAsString(Map.of("filterId", id)));
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MILLIS); }

    private AssetOperationException versionConflict() {
        return AssetOperationException.conflict("ASSET_SAVED_FILTER_VERSION_CONFLICT",
                "The saved filter version changed.");
    }

    private AssetOperationException idempotencyConflict() {
        return AssetOperationException.conflict("ASSET_SAVED_FILTER_IDEMPOTENCY_CONFLICT",
                "The key has another payload.");
    }
}
