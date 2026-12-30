package com.fams.loss;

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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RecoveryRouteContractTest {
    private static final Instant NOW = Instant.parse("2026-01-02T10:00:00Z");
    private static final String PROOF = "0123456789";
    private final LossService service = new LossService(null, null, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC), null, null, null, null, null, null, null, null, null, null);
    private final LossReadRepository.Report row = mock(LossReadRepository.Report.class);

    @ParameterizedTest
    @ValueSource(strings = {"transferRecoveryFacts", "returnRecoveryFacts", "damagedRecoveryFacts", "factoryRecoveryFacts"})
    void allRoutesEnforceTheSameTimeAndPhysicalEvidenceBeforeChoosingDestination(String method) {
        var time = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        when(row.lastSeenAt()).thenReturn(time.minusMinutes(2));
        when(row.confirmedLostAt()).thenReturn(time.minusMinutes(1));
        when(row.sourceSnapshotJson()).thenReturn("{\"locationId\":1}");
        reject(method, NOW.plusNanos(1), true, PROOF, "LOSS_TIME_INVALID");
        reject(method, NOW.plusSeconds(3), true, PROOF, "LOSS_TIME_INVALID");
        reject(method, NOW.minusSeconds(121), true, PROOF, "LOSS_RECOVERY_TIME_INVALID");
        reject(method, NOW.minusSeconds(61), true, PROOF, "LOSS_RECOVERY_TIME_INVALID");
        reject(method, NOW, false, PROOF, "LOSS_RECOVERY_EVIDENCE_REQUIRED");
        reject(method, NOW, true, " 123456789 ", "LOSS_RECOVERY_EVIDENCE_REQUIRED");
        boolean damaged = "damagedRecoveryFacts".equals(method);
        String condition = damaged ? "DAMAGED" : "INTACT";
        assertThatCode(() -> check(method, NOW.minusSeconds(60), true, PROOF, condition, damaged))
                .doesNotThrowAnyException();
        when(row.confirmedLostAt()).thenReturn(null);
        assertThatCode(() -> check(method, NOW.minusSeconds(120), true, PROOF, condition, damaged))
                .doesNotThrowAnyException();
    }

    @Test
    void destinationsKeepDistinctConditionAndCustodianRules() {
        when(row.lastSeenAt()).thenReturn(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        String returning = "returnRecoveryFacts";
        String damaged = "damagedRecoveryFacts";
        assertThatThrownBy(() -> check(returning, NOW, true, PROOF, "DAMAGED", false))
                .hasMessage("LOSS_RETURN_RECOVERY_REQUIRED");
        assertThatThrownBy(() -> check(returning, NOW, true, PROOF, "INTACT", true))
                .hasMessage("LOSS_RETURN_RECOVERY_REQUIRED");
        assertThatThrownBy(() -> check(damaged, NOW, true, PROOF, "INTACT", true))
                .hasMessage("LOSS_LINKED_RECOVERY_REQUIRED");
        assertThatThrownBy(() -> check(damaged, NOW, true, PROOF, "DAMAGED", false))
                .hasMessage("LOSS_LINKED_RECOVERY_REQUIRED");
        assertThatThrownBy(() -> check("factoryRecoveryFacts", NOW, true, PROOF, "OTHER", false))
                .hasMessage("LOSS_RECOVERY_EVIDENCE_REQUIRED");
    }

    private void reject(String method, Instant found, boolean verified, String proof, String expected) {
        assertThatThrownBy(() -> check(method, found, verified, proof, "INTACT", false))
                .isInstanceOf(LossFailure.class).hasMessage(expected);
    }

    private void check(String method, Instant found, boolean verified, String proof, String condition, boolean same) {
        var facts = new LossInput.RecoveryFacts(found, "A", null, 2, 1, verified, condition, same, proof);
        ReflectionTestUtils.invokeMethod(service, method, row, facts);
    }
}
