package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ObservationProvenanceTest {
    private static final LocalDateTime BASE = LocalDateTime.of(2026, 1, 1, 10, 0);
    private final ObjectMapper json = new ObjectMapper();
    private final InventoryLateRepository late = mock(InventoryLateRepository.class);
    private final InventoryLateDamageService damage = new InventoryLateDamageService(null, late, null,
            json, null, null, null, Clock.systemUTC());

    @Test
    void nonexistentLateCaseIsNotReportedAsDamaged() {
        assertThatThrownBy(this::source).isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_LATE_CASE_NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(strings = {"snapshot", "facts", "condition", "outcome", "item", "missing", "asset"})
    void rejectChangedLateEvidenceBeforeOpeningRepair(String change) {
        var facts = json.createObjectNode();
        facts.putObject("actual").put("condition", "condition".equals(change) ? "GOOD" : "DAMAGED");
        var snapshot = json.createObjectNode().put("assetId", "3");
        snapshot.set("facts", facts);
        String stored = snapshot.toString();
        var origin = new InventoryLateRepository.DamageOrigin(stored,
                "snapshot".equals(change) ? "stale" : InventoryFingerprint.hash(stored), "event",
                "item".equals(change) ? null : 4L, BASE, "facts".equals(change) ? "{}" : facts.toString(),
                "outcome".equals(change) ? "EXPIRED" : "LATE_REVIEW");
        when(late.damageOrigin(1, 2)).thenReturn(origin);
        if ("missing".equals(change)) {
            when(late.sharedAssetId(1, 4)).thenReturn(null);
        } else {
            when(late.sharedAssetId(1, 4)).thenReturn("asset".equals(change) ? 9L : 3L);
        }
        assertThatThrownBy(this::source).isInstanceOf(InventoryFailure.class)
                .hasMessage("INVENTORY_LATE_DAMAGE_SOURCE_CHANGED");
    }

    private void source() {
        ReflectionTestUtils.invokeMethod(damage, "source", 1L, 2L);
    }

    @ParameterizedTest
    @CsvSource({",0,0,false", "0,,0,false", "-1,0,0,false", "3,0,0,false", "1,3,0,false",
            "0,0,259200,false", "2,0,0,true", "0,0,259199,true"})
    void counterObservationNeedsTrustedCalibrationWithinPublicationAndRetention(
            Integer observed, Integer persisted, int received, boolean valid) {
        var reads = mock(InventoryNormalReviewRepository.class);
        var service = new InventoryFindingService(null, null, reads, null, null, json,
                null, null, null, null, Clock.systemUTC());
        var original = mock(InventoryNormalReviewRepository.Observation.class);
        when(original.receivedAt()).thenReturn(BASE.minusMinutes(1));
        var task = mock(InventoryTaskRepository.Task.class);
        when(task.publishedAt()).thenReturn(BASE);
        var counter = mock(InventoryNormalReviewRepository.Observation.class);
        when(counter.calibratedObservedAt()).thenReturn(observed == null ? null : BASE.plusSeconds(observed));
        when(counter.calibratedPersistedAt()).thenReturn(persisted == null ? null : BASE.plusSeconds(persisted));
        when(counter.receivedAt()).thenReturn(BASE.plusSeconds(received));
        when(reads.findingObservation(1, 3, true)).thenReturn(counter);
        var input = new InventoryFindingInput.Recollection(1, 3, "重新采集", "已复核现场采集时间及记录");
        if (valid) {
            Instant result = ReflectionTestUtils.invokeMethod(service, "requireCounterObservation",
                    input, 2L, 1L, original, task);
            assertThat(result).isEqualTo(BASE.plusSeconds(observed).toInstant(ZoneOffset.UTC));
        } else {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "requireCounterObservation",
                    input, 2L, 1L, original, task)).hasMessage("INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
    }
}
