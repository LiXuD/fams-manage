package com.fams.loss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;

class LossScrapEligibilityTest {
    private final ObjectMapper json = new ObjectMapper();
    private final LossReadRepository.Report report = mock(LossReadRepository.Report.class);
    private static final LocalDateTime TIME = LocalDateTime.of(2026, 1, 1, 10, 0);

    @ParameterizedTest
    @CsvSource({"0,2,3,false", "1,0,3,false", "1,2,0,false", "1,2,4,false", "1,2,3,true"})
    void factoryRequiresMatchingPositiveIds(long repair, long round, long processor, boolean accepted) {
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        when(report.processorAccountId()).thenReturn(3L);
        when(report.confirmedLostAt()).thenReturn(TIME);
        when(report.confirmationSnapshotJson()).thenReturn("{}");
        var source = json.createObjectNode().put("lifecycle", "FACTORY_REPAIR");
        source.putObject("factorySource").put("repairId", repair).put("roundId", round)
                .put("processorAccountId", processor);
        assertThat(LossScrapSourcePort.confirmedScrapSource(report, source)).isEqualTo(accepted);
    }

    @Test
    void bothConfirmationFieldsRequiredAndRecoveryEndsEligibility() {
        var source = json.createObjectNode().put("lifecycle", "BORROWED");
        assertThat(LossScrapSourcePort.confirmedScrapSource(report, source)).isFalse();
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        assertThat(LossScrapSourcePort.confirmedScrapSource(report, source)).isFalse();
        when(report.confirmationSnapshotJson()).thenReturn("{}");
        assertThat(LossScrapSourcePort.confirmedScrapSource(report, source)).isFalse();
        when(report.confirmedLostAt()).thenReturn(TIME);
        assertThat(LossScrapSourcePort.confirmedScrapSource(report, source)).isTrue();
        when(report.recoveredAt()).thenReturn(TIME.plusHours(1));
        assertThat(LossScrapSourcePort.confirmedScrapSource(report, source)).isFalse();
    }
}
