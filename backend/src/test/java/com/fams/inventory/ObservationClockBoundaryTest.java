package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ObservationClockBoundaryTest {
    private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void untrustedClockCannotProduceCalibratedTimes() {
        var input = mock(InventoryObservationInput.Observation.class);
        when(input.rawObservedAt()).thenReturn(BASE);
        when(input.firstPersistedAt()).thenReturn(BASE);
        when(input.expiresAt()).thenReturn(BASE.plusSeconds(259200));
        reject(input, null, BASE);
        reject(input, BASE, null);
        when(input.clockAnomaly()).thenReturn(true);
        reject(input, BASE, BASE);
        when(input.clockAnomaly()).thenReturn(false);
        when(input.source()).thenReturn("SCAN");
        when(input.rawScannedAt()).thenReturn(null);
        reject(input, BASE, BASE);
        when(input.rawScannedAt()).thenReturn(BASE.plusSeconds(3));
        reject(input, BASE, BASE);
        when(input.rawScannedAt()).thenReturn(BASE.plusSeconds(2));
        reject(input, BASE, BASE.plusSeconds(301));
        when(input.expiresAt()).thenReturn(BASE.plusSeconds(259201));
        reject(input, BASE, BASE);
    }

    private void reject(InventoryObservationInput.Observation input, Instant client, Instant server) {
        var result = InventoryObservationTime.evaluate(input, client, server, BASE);
        assertThat(result).isEqualTo(new InventoryObservationTime.Result("TIME_REVIEW", null, null));
    }
}
