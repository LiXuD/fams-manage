package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.BusinessParameterSnapshot;
import com.fams.product.contract.model.NumberingTarget;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class MasterDataBranchTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    @Test
    void calendarRequiresSnapshotWorkingDaysAndDisjointOverrides() {
        var snapshot = mock(BusinessParameterSnapshot.class);
        when(snapshot.getTimezone()).thenReturn("Asia/Shanghai");
        assertThat(invalid(null).getMessage()).contains("snapshot is required");
        when(snapshot.getWorkWeek()).thenReturn(null);
        assertThat(invalid(snapshot).getMessage()).contains("work week");
        when(snapshot.getWorkWeek()).thenReturn(Set.of());
        assertThat(invalid(snapshot).getMessage()).contains("work week");
        when(snapshot.getWorkWeek()).thenReturn(Set.of(BusinessParameterSnapshot.WorkWeekEnum.values()[0]));
        var separate = json.readTree("""
                {"snapshot":{"workWeek":[1],"holidays":["2026-01-01"],"adjustedWorkdays":["2026-01-02"]}}
                """);
        var service = new BusinessParameterService(null, null, null, json, clock);
        var afterCalendar = assertThrows(MasterDataOperationException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "validate", separate, snapshot));
        assertThat(afterCalendar.code()).isEqualTo("BUSINESS_PARAMETER_DURATION_INVALID");
        assertThat(invalid(snapshot).code()).isEqualTo("BUSINESS_PARAMETER_DATE_CONFLICT");
    }

    private MasterDataOperationException invalid(BusinessParameterSnapshot snapshot) {
        var raw = json.readTree("""
                {"snapshot":{"workWeek":[1],"holidays":["2026-01-01"],"adjustedWorkdays":["2026-01-01"]}}
                """);
        var service = new BusinessParameterService(null, null, null, json, clock);
        return assertThrows(MasterDataOperationException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "validate", raw, snapshot));
    }

    @Test
    void standaloneCarriageReturnSeparatesRowsWithoutEatingTheNextCharacter() {
        var rows = new IdentityImportParser().parse(IdentityImportParser.HEADER
                + "\rORGANIZATION,CREATE,O1,总部,,,,\rORGANIZATION,CREATE,O2,部门,O1,,,");
        assertThat(rows).extracting(IdentityImportRow::code).containsExactly("O1", "O2");
        assertThat(rows).extracting(IdentityImportRow::rowNumber).containsExactly(2, 3);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "")
    void missingAndEmptyPrefixShareNamespaceAndInsertMustSucceed(String prefix) {
        var rules = mock(NumberingRuleRepository.class);
        var rows = mock(NumberAllocationRepository.class);
        var parameters = mock(BusinessParameterService.class);
        var rule = new NumberingRuleRow(1, "rule", "ASSET", "ENTERPRISE", prefix, "NONE", 3, "ACTIVE", 1);
        when(rules.findActiveTarget("ASSET")).thenReturn(rule);
        when(rules.findForUpdate(1)).thenReturn(rule);
        when(parameters.currentZoneOrDefault()).thenReturn(ZoneOffset.UTC);
        String namespace = "ASSET:ENTERPRISE::NONE:";
        when(rows.lockSequence(namespace)).thenReturn(7L);
        when(rows.advanceSequence(namespace, 7L, 8L, Instant.EPOCH)).thenReturn(1);
        var service = new NumberAllocationService(rules, rows, parameters, clock);
        var error = assertThrows(MasterDataOperationException.class,
                () -> service.reserve(NumberingTarget.ASSET, null, 1));
        assertThat(error.code()).isEqualTo("MASTER_DATA_WRITE_CONFLICT");
        assertThat(error.getMessage()).contains("reservation failed");
        verify(rows).insert(argThat(row -> namespace.equals(row.getNamespace())
                && "ASSET-E-N-N-008".equals(row.getRendered())));
    }
}
