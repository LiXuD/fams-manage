package com.fams.masterdata;

import static com.fams.masterdata.CatalogRules.requireOne;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Catalog receipts and audits join the caller's transaction. Each catalog owns its resource type. */
@Component
@Profile("fams-product")
final class CatalogWrites {
    private static final Duration IDEMPOTENCY_RETENTION = Duration.ofHours(24);
    private final IdentityMasterDataRepository repository;
    private final ObjectMapper json;
    private final Clock clock;

    CatalogWrites(IdentityMasterDataRepository repository, ObjectMapper json, Clock authClock) {
        this.repository = repository;
        this.json = json;
        this.clock = authClock;
    }

    <T> Optional<T> replay(long actorId, String operation, String key, String digest, Class<T> type) {
        var existing = repository.findIdempotency(actorId, operation, key, clock.instant());
        if (existing == null) {
            return Optional.empty();
        }
        if (!existing.payloadSha256().equals(digest)) {
            throw MasterDataOperationException.idempotencyConflict();
        }
        return Optional.of(json.readValue(existing.responseBodyJson(), type));
    }

    void record(long actorId, String operation, String key, String digest, int status, Object result, Target target) {
        Instant now = clock.instant();
        requireOne(repository.insertIdempotency(actorId, operation, key, digest, status,
                json.writeValueAsString(result), target.type(), Long.parseLong(target.id()),
                target.version(), now, now.plus(IDEMPOTENCY_RETENTION)));
    }

    void audit(long actorId, UUID requestId, String action, long targetId, Instant now) {
        requireOne(MasterDataAudit.append(repository, json, actorId, requestId, action, targetId, now));
    }

    record Target(String type, String id, Long version) { }
}
