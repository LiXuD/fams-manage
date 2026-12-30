package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetScrapPort;
import com.fams.business.InitialScrapPort;
import com.fams.loan.LoanRepairPort;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ScrapRepairOpeningTest {
    private static final String METHOD = "FACTORY_RETAINED";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ScrapInitialRepository requests = mock(ScrapInitialRepository.class);
    private final AssetScrapPort assets = mock(AssetScrapPort.class);
    private final ScrapInitialPort port = new ScrapInitialPort(db, requests, new ObjectMapper(), assets,
            mock(LoanRepairPort.class), null, null);

    @Test
    void rejectNonRepairAndHeaderRowBeforeLoadingAsset() {
        rejectRepair(opening("IN_USE", 2));
        rejectRepair(opening("UNDER_REPAIR", 1));
        verifyNoInteractions(assets, requests, db);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void failedRepairLockOrStageChangeCannotCloseOriginalTodo(int changed) {
        var input = opening("UNDER_REPAIR", 2);
        when(requests.lockRepair(input)).thenReturn(new ScrapInitialRepository.Repair(4, "{}"));
        when(requests.insertOpening(any())).thenReturn(5L);
        when(db.update(contains("UPDATE fams_asset_business_lock"), any(Object[].class))).thenReturn(changed);
        rejectRepair(input);
        verify(db, never()).update(contains("fams_todo"), any(Object[].class));
    }

    @Test
    void dispositionCannotBeFutureDatedOrDifferentFromApprovedMethod() {
        var input = opening("FACTORY_REPAIR", 2);
        rejectFactory(input, METHOD, Instant.EPOCH.plusMillis(1));
        rejectFactory(input, "FACTORY_DESTROYED", Instant.EPOCH);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void failedFactoryLockOrStageUpdateCannotPublishSuccess(int changed) {
        var input = opening("FACTORY_REPAIR", 2);
        when(requests.lockFactoryDispositionSource(input, Instant.EPOCH)).thenReturn(
                new ScrapInitialRepository.FactoryDispositionSource(3, 4, "{}"));
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(5L);
        when(requests.insertOpening(any())).thenReturn(6L);
        when(db.update(contains("UPDATE fams_asset_business_lock"), any(Object[].class))).thenReturn(changed);
        rejectFactory(input, METHOD, Instant.EPOCH);
        verify(db, never()).update(contains("fams_todo"), any(Object[].class));
    }

    private InitialScrapPort.Opening opening(String lifecycle, int row) {
        return new InitialScrapPort.Opening(1, lifecycle, "故障", "损坏", METHOD, 2, UUID.randomUUID(), row, Instant.EPOCH);
    }

    private void rejectRepair(InitialScrapPort.Opening input) {
        assertThatThrownBy(() -> port.openRepair(input)).isInstanceOf(IllegalStateException.class)
                .hasMessage("ASSET_IMPORT_SCRAP_FACT_INVALID");
    }

    private void rejectFactory(InitialScrapPort.Opening input, String method, Instant time) {
        var fact = new InitialScrapPort.FactoryDisposition(method, time, "厂家确认");
        assertThatThrownBy(() -> port.openFactoryDisposition(input, fact)).isInstanceOf(IllegalStateException.class)
                .hasMessage("ASSET_IMPORT_FACTORY_DISPOSITION_INVALID");
    }
}
