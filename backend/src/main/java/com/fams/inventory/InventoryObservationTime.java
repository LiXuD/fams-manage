package com.fams.inventory;

import java.time.Duration;
import java.time.Instant;

/**
 * Calibration bounds confidence; client clocks never grant authorization or a new retention window.
 */
final class InventoryObservationTime {
    private static final Duration RETENTION = Duration.ofHours(72);
    private static final Duration CLOCK_TOLERANCE = Duration.ofSeconds(2);
    private static final Duration MAX_CLOCK_DRIFT = Duration.ofMinutes(5);

    record Result(String decision, Instant observedAt, Instant persistedAt) {}

    private InventoryObservationTime() {}

    static Result evaluate(
            InventoryObservationInput.Observation input,
            Instant clientAnchor,
            Instant serverAnchor,
            Instant received) {
        if (!hasTrustedAnchor(input, clientAnchor, serverAnchor)) {
            return new Result("TIME_REVIEW", null, null);
        }
        Duration elapsed = Duration.between(clientAnchor, input.firstPersistedAt());
        Instant persisted = serverAnchor.plus(elapsed);
        Instant observed = serverAnchor.plus(Duration.between(clientAnchor, input.rawObservedAt()));
        if (elapsed.isNegative() || elapsed.compareTo(RETENTION) > 0
                || persisted.isAfter(received.plus(CLOCK_TOLERANCE))
                || observed.isAfter(persisted.plus(CLOCK_TOLERANCE))
                || observed.isBefore(serverAnchor.minus(CLOCK_TOLERANCE))) {
            return new Result("TIME_REVIEW", observed, persisted);
        }
        if (!received.isBefore(persisted.plus(RETENTION))) {
            return new Result("EXPIRED", observed, persisted);
        }
        return new Result("VALID", observed, persisted);
    }

    private static boolean hasTrustedAnchor(InventoryObservationInput.Observation input,
            Instant clientAnchor, Instant serverAnchor) {
        if (clientAnchor == null || serverAnchor == null || input.clockAnomaly()) {
            return false;
        }
        Instant scan = input.rawScannedAt();
        if ("SCAN".equals(input.source()) && scan == null) {
            return false;
        }
        if (scan != null && scan.isAfter(input.rawObservedAt().plus(CLOCK_TOLERANCE))) {
            return false;
        }
        return Duration.between(clientAnchor, serverAnchor).abs().compareTo(MAX_CLOCK_DRIFT) <= 0
                && input.expiresAt().equals(input.firstPersistedAt().plus(RETENTION));
    }
}
