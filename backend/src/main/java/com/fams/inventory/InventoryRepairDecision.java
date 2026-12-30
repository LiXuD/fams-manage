package com.fams.inventory;

import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.inventory.InventoryDifferenceInput.Damage;
import com.fams.repair.InventoryRepairPort;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Both damage routes use the same repair port after their own role, version and source checks. */
final class InventoryRepairDecision {
    private static final int MIN_FAULT_LENGTH = 3;
    private static final int MAX_FAULT_LENGTH = 2000;
    private final InventoryRepairPort repairs;
    private final ObjectMapper json;
    private final Clock clock;

    enum Kind { CONDITION, LATE }

    record Source(Kind kind, long taskId, long observationId, String clientEventId,
            LocalDateTime observedAt, String factsJson) {
        // Late submissions have always used a separate idempotency namespace.
        UUID creationKey(UUID key) {
            if (kind == Kind.CONDITION) {
                return key;
            }
            String value = "inventory-late-damage:" + taskId + ":" + observationId + ":" + key;
            return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
        }
    }

    record Request(String method, long assetVersion, Damage damage, String evidence) { }

    InventoryRepairDecision(InventoryRepairPort repairs, ObjectMapper json, Clock clock) {
        this.repairs = repairs;
        this.json = json;
        this.clock = clock;
    }

    InventoryRepairPort.Link apply(Actor actor, long asset, UUID key, Long existing, Source source, Request request) {
        try {
            if ("REFRESH_REPAIR".equals(request.method())) {
                if (existing == null) {
                    throw new InventoryFailure(409, "INVENTORY_REPAIR_LINK_REQUIRED");
                }
                return repairs.progress(actor, existing, asset);
            }
            var damage = request.damage();
            var evidence = verifiedEvidence(source, damage, request.evidence());
            if ("FORMAL_REPAIR".equals(request.method())) {
                String fault = verifiedFault(source.kind(), damage);
                return repairs.create(actor, source.creationKey(key), asset, request.assetVersion(),
                        fault, damage.impact(), evidence);
            }
            if (!"LINK_REPAIR".equals(request.method()) || damage.repairId() == null || damage.repairVersion() == null) {
                throw new InventoryFailure(400, "INVENTORY_REPAIR_LINK_REQUIRED");
            }
            return repairs.link(actor, damage.repairId(), asset, damage.repairVersion(), evidence);
        } catch (InventoryRepairPort.Failure failure) {
            throw new InventoryFailure(failure.status(), failure.getMessage());
        }
    }

    private InventoryRepairPort.Evidence verifiedEvidence(Source source, Damage damage, String evidence) {
        if (damage == null || !damage.physicalDamageChecked() || !damage.discoveryTimeVerified()
                || damage.verifiedDiscoveryAt() == null || damage.verifiedDiscoveryAt().isAfter(clock.instant())
                || !damage.verifiedDiscoveryAt().equals(damage.verifiedDiscoveryAt().truncatedTo(ChronoUnit.MILLIS))) {
            throw new InventoryFailure(400, "INVENTORY_REPAIR_VERIFICATION_REQUIRED");
        }
        var photos = new ArrayList<UUID>();
        for (var photo : json.readTree(source.factsJson()).path("photoIds")) {
            photos.add(UUID.fromString(photo.asText()));
        }
        if (source.kind() == Kind.LATE && photos.isEmpty()) {
            throw new InventoryFailure(409, "INVENTORY_REPAIR_ORIGINAL_PHOTO_REQUIRED");
        }
        return new InventoryRepairPort.Evidence(source.kind().name(), Long.toString(source.taskId()),
                Long.toString(source.observationId()), source.clientEventId(), photos,
                SelectionViews.timeValue(source.observedAt()), source.factsJson(), damage.verifiedDiscoveryAt(),
                source.kind() == Kind.LATE ? evidence.strip() : evidence);
    }

    private static String verifiedFault(Kind kind, Damage damage) {
        String raw = damage.fault();
        if (damage.repairId() != null || raw == null || raw.isBlank() || raw.length() > MAX_FAULT_LENGTH
                || damage.impact() == null || !List.of("LOW", "MEDIUM", "HIGH").contains(damage.impact())) {
            throw new InventoryFailure(400, "INVENTORY_REPAIR_SUBMISSION_INVALID");
        }
        String fault = kind == Kind.LATE ? raw.strip() : raw;
        if (fault.length() < MIN_FAULT_LENGTH) {
            throw new InventoryFailure(400, "INVENTORY_REPAIR_SUBMISSION_INVALID");
        }
        return fault;
    }

    static String progressStatus(String repairStatus) {
        return switch (repairStatus) {
            case "COMPLETED" -> "CLOSED";
            case "REJECTED", "CANCELLED" -> "OPEN";
            default -> "PROCESSING";
        };
    }
}
