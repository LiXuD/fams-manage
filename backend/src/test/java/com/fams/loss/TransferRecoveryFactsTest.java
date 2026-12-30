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
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class TransferRecoveryFactsTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String EVIDENCE = "0123456789";
    private final LossService service = new LossService(null, null, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC), null, null, null, null, null, null, null, null, null, null);

    @ParameterizedTest
    @CsvSource({"-121,false,LOSS_RECOVERY_TIME_INVALID", "-61,true,LOSS_RECOVERY_TIME_INVALID",
            "3,true,LOSS_TIME_INVALID"})
    void recoveryCannotPrecedeLastSightingOrConfirmation(int seconds, boolean confirmed, String code) {
        assertThatThrownBy(() -> check(confirmed, NOW.plusSeconds(seconds), true, EVIDENCE, "INTACT", false, 1))
                .isInstanceOf(LossFailure.class).hasMessage(code);
    }

    @Test
    void transferRequiresEvidenceAndChangedCustodyOrLocation() {
        assertThatThrownBy(() -> check(true, NOW, false, EVIDENCE, "INTACT", false, 1))
                .hasMessage("LOSS_RECOVERY_EVIDENCE_REQUIRED");
        assertThatThrownBy(() -> check(true, NOW, true, " 123456789 ", "INTACT", false, 1))
                .hasMessage("LOSS_RECOVERY_EVIDENCE_REQUIRED");
        assertThatThrownBy(() -> check(true, NOW, true, EVIDENCE, "DAMAGED", false, 1))
                .hasMessage("LOSS_TRANSFER_RECOVERY_REQUIRED");
        assertThatThrownBy(() -> check(true, NOW, true, EVIDENCE, "INTACT", true, 1))
                .hasMessage("LOSS_TRANSFER_RECOVERY_REQUIRED");
        assertThatCode(() -> check(false, NOW, true, EVIDENCE, "INTACT", true, 2)).doesNotThrowAnyException();
        assertThatCode(() -> check(true, NOW, true, EVIDENCE, "INTACT", false, 1)).doesNotThrowAnyException();
    }

    private void check(boolean confirmed, Instant found, boolean verified, String proof,
            String condition, boolean same, long location) {
        var report = mock(LossReadRepository.Report.class);
        var time = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        when(report.lastSeenAt()).thenReturn(time.minusMinutes(2));
        when(report.confirmedLostAt()).thenReturn(confirmed ? time.minusMinutes(1) : null);
        when(report.sourceSnapshotJson()).thenReturn("{\"locationId\":1}");
        var facts = new LossInput.RecoveryFacts(found, "A01", null, location, 1, verified, condition, same, proof);
        ReflectionTestUtils.invokeMethod(service, "transferRecoveryFacts", report, facts);
    }
}
