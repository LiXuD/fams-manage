package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.NumberingTarget;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class NumberReservationRaceTest {
    private final NumberingRuleRepository rules = mock(NumberingRuleRepository.class);
    private final NumberAllocationRepository reservations = mock(NumberAllocationRepository.class);
    private final BusinessParameterService parameters = mock(BusinessParameterService.class);
    private final NumberAllocationService service = new NumberAllocationService(rules, reservations, parameters,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

    @Test
    void missingDisabledOrRetargetedRuleCannotAllocate() {
        var active = rule("ASSET", "ACTIVE", "NONE");
        when(rules.findActiveTarget("ASSET")).thenReturn(active);
        when(rules.findForUpdate(1)).thenReturn(null, rule("ASSET", "DISABLED", "NONE"),
                rule("OTHER", "ACTIVE", "NONE"));
        for (int attempt = 0; attempt < 3; attempt++) {
            reject("NUMBERING_RULE_UNAVAILABLE");
        }
        verifyNoInteractions(reservations);
    }

    @Test
    void invalidDatePartCannotCreateSequence() {
        var invalid = rule("ASSET", "ACTIVE", "OTHER");
        when(rules.findActiveTarget("ASSET")).thenReturn(invalid);
        when(rules.findForUpdate(1)).thenReturn(invalid);
        when(parameters.currentZoneOrDefault()).thenReturn(ZoneOffset.UTC);
        reject("MASTER_DATA_INVALID");
        verifyNoInteractions(reservations);
    }

    @Test
    void missingOrConcurrentlyAdvancedSequenceCannotInsertReservation() {
        var active = rule("ASSET", "ACTIVE", "NONE");
        when(rules.findActiveTarget("ASSET")).thenReturn(active);
        when(rules.findForUpdate(1)).thenReturn(active);
        when(parameters.currentZoneOrDefault()).thenReturn(ZoneOffset.UTC);
        when(reservations.lockSequence(anyString())).thenReturn(null, 5L);
        reject("MASTER_DATA_WRITE_CONFLICT");
        reject("MASTER_DATA_WRITE_CONFLICT");
        verify(reservations).advanceSequence("ASSET:ENTERPRISE:A:NONE:", 5L, 7L, Instant.EPOCH);
        verify(reservations, never()).insert(any());
    }

    private NumberingRuleRow rule(String target, String status, String format) {
        return new NumberingRuleRow(1, "rule", target, "ENTERPRISE", "A", format, 4, status, 1);
    }

    private void reject(String code) {
        var failure = assertThrows(MasterDataOperationException.class,
                () -> service.reserve(NumberingTarget.ASSET, null, 2));
        assertThat(failure.code()).isEqualTo(code);
    }
}
