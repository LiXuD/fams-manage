package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ParameterActivationTest {
    private static final Instant NOW = Instant.parse("2026-12-28T00:00:00Z");
    private final ObjectMapper json = new ObjectMapper();
    private final BusinessParameterRepository rows = mock(BusinessParameterRepository.class);
    private final BusinessParameterService service = new BusinessParameterService(rows,
            mock(IdentityMasterDataRepository.class), mock(MasterDataFingerprint.class), json,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void activationRequiresMatchingSingletonAndExistingAdministrator() {
        reject("BUSINESS_PARAMETER_VERSION_CONFLICT");
        when(rows.lockState()).thenReturn(new BusinessParameterState(2, 3L));
        reject("BUSINESS_PARAMETER_VERSION_CONFLICT");
        when(rows.lockState()).thenReturn(new BusinessParameterState(1, null));
        reject("MASTER_DATA_NOT_FOUND");
        verify(rows, never()).insert(any());
    }

    @Test
    void cannotReplaceVersionAtSameInstantOrWhenSupersedeLostRace() {
        when(rows.lockState()).thenReturn(new BusinessParameterState(1, 3L));
        when(rows.accountUsername(4)).thenReturn("admin");
        when(rows.find(3)).thenReturn(existing(NOW));
        reject("BUSINESS_PARAMETER_VERSION_CONFLICT");
        verify(rows, never()).supersede(3);
        when(rows.find(3)).thenReturn(existing(NOW.minusMillis(1)));
        reject("BUSINESS_PARAMETER_VERSION_CONFLICT");
        verify(rows).supersede(3);
        verify(rows, never()).insert(any());
    }

    private BusinessParameterRow existing(Instant time) {
        return new BusinessParameterRow(3, 1, "ACTIVE", time, 4, "admin", "{}");
    }

    private void reject(String code) {
        var raw = json.readTree("""
                {"snapshot":{"timezone":"UTC","workWeek":["MONDAY"],"holidays":[],"adjustedWorkdays":[],
                  "adminDecisionDeadlineWorkdays":1,"warehouseClaimDeadlineWorkdays":1,
                  "warehouseFirstExecutionDeadlineWorkdays":1,"handoverAcceptanceDeadlineNaturalDays":1,
                  "notificationEscalationThresholds":{"administratorUnreadHours":1,
                  "onDutyWarehouseOperatorUnreadHours":1,"firstExecutionOverdueNaturalDays":1,"receiptDueUnreadHours":1}}}
                """);
        var failure = assertThrows(MasterDataOperationException.class,
                () -> service.create(4, 1, raw, "key", UUID.randomUUID()));
        assertThat(failure.code()).isEqualTo(code);
    }
}
