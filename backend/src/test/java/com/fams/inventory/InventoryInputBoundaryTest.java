package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class InventoryInputBoundaryTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void rangeBindsReferencesInOrderAndRejectsUnsupportedFilters() {
        var valid = new InventoryInput.Range(1L, 2L, 3L, 4L, 5L, "IN_USE", "LOST", 6L);
        var query = InventoryRange.predicate(valid);
        assertThat(query.args()).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, "IN_USE", "LOST");
        assertThat(query.sql()).doesNotContain("IN_USE", "LOST");
        invalidRange(null);
        invalidRange(new InventoryInput.Range(0L, null, null, null, null, null, null, null));
        invalidRange(new InventoryInput.Range(null, null, null, null, null, "INVALID", null, null));
        invalidRange(new InventoryInput.Range(null, null, null, null, null, null, "INVALID", null));
    }

    private void invalidRange(InventoryInput.Range range) {
        assertThatThrownBy(() -> InventoryRange.predicate(range))
                .isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_RANGE_INVALID");
    }

    @Test
    void draftRequiresBoundedNameAndStrictlyOrderedMillisecondTimes() {
        Instant due = START.plusSeconds(1);
        invalidDraft(null, START, due);
        invalidDraft(" ", START, due);
        invalidDraft("字".repeat(129), START, due);
        invalidDraft("盘点", null, due);
        invalidDraft("盘点", START, null);
        invalidDraft("盘点", START, START);
        invalidDraft("盘点", START.plusNanos(1), due);
        invalidDraft("盘点", START, due.plusNanos(1));
        assertThatCode(() -> draft("字".repeat(128), START, START.plusMillis(1))).doesNotThrowAnyException();
    }

    private void invalidDraft(String name, Instant start, Instant due) {
        assertThatThrownBy(() -> draft(name, start, due))
                .isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_DRAFT_INVALID");
    }

    private void draft(String name, Instant start, Instant due) {
        var range = new InventoryInput.Range(null, null, null, null, null, null, null, null);
        var service = new InventoryService(null, null, new ObjectMapper(), Clock.systemUTC(), null, null, null, null);
        ReflectionTestUtils.invokeMethod(service, "validateDraft", new InventoryInput.Draft(name, range, start, due));
    }

    @Test
    void lateDamageRequiresNewRepairAndVerifiedDescription() {
        invalidDamage(1L, "损坏情况", "LOW");
        invalidDamage(null, null, "HIGH");
        invalidDamage(null, " ", "HIGH");
        invalidDamage(null, "字".repeat(2001), "HIGH");
        invalidDamage(null, "损坏情况", null);
        invalidDamage(null, "损坏情况", "OTHER");
        invalidDamage(null, " 坏 ", "LOW");
        assertThat(fault(null, " 外壳损坏 ", "MEDIUM")).isEqualTo("外壳损坏");
    }

    private void invalidDamage(Long repair, String fault, String impact) {
        assertThatThrownBy(() -> fault(repair, fault, impact))
                .isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_REPAIR_SUBMISSION_INVALID");
    }

    private String fault(Long repair, String fault, String impact) {
        var damage = new InventoryDifferenceInput.Damage(repair, null, START, fault, impact, true, true);
        return ReflectionTestUtils.invokeMethod(InventoryRepairDecision.class, "verifiedFault",
                InventoryRepairDecision.Kind.LATE, damage);
    }

    @ParameterizedTest
    @CsvSource({"0,0,259200,0,2,true", "-1,0,259200,0,0,false", "259201,0,259200,0,0,false",
            "0,301,259200,0,0,false", "0,-301,259200,0,0,false", "0,0,259199,0,0,false",
            "0,0,259200,259200,0,false", "0,0,259200,-3,0,false", "0,0,259200,0,3,false",
            "259200,300,259200,-2,2,true"})
    void retentionHonorsCalibrationExpiryAndObservationTolerance(
            int elapsed, int drift, int expires, int received, int verified, boolean accepted) {
        var selections = mock(InventorySelectionRepository.class);
        var service = new InventorySelectionService(null, null, selections, new ObjectMapper(),
                null, null, Clock.systemUTC(), null);
        var first = LocalDateTime.ofInstant(START, ZoneOffset.UTC);
        var persisted = first.plusSeconds(drift);
        var calibration = new InventorySelectionRepository.Calibration(
                first.minusSeconds(elapsed), persisted.minusSeconds(elapsed));
        when(selections.sharedCalibration("key")).thenReturn(calibration);
        var row = new InventorySelectionRepository.Observation(1, 2L, 0, first, first.plusSeconds(expires),
                persisted, persisted, "key", persisted.plusSeconds(received), "{}", "TIME_REVIEW", "{}");
        var time = persisted.plusSeconds(verified).toInstant(ZoneOffset.UTC);
        if (accepted) {
            assertThatCode(() -> ReflectionTestUtils.invokeMethod(service, "retention", row, time))
                    .doesNotThrowAnyException();
        } else {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "retention", row, time))
                    .isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
    }
}
