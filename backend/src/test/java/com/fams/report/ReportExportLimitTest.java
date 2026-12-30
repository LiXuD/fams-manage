package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.auth.AssetLedgerExportAccess;
import com.fams.auth.RepairCostAccess;
import com.fams.masterdata.AssetMasterDataPort;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ReportExportLimitTest {
    private static final LocalDate START = LocalDate.of(2024, 1, 1);
    private static final LocalDate END = START.plusYears(1);
    private final Clock clock = Clock.systemUTC();
    private final AssetLedgerExportAccess access = mock(AssetLedgerExportAccess.class);
    private final AssetActorContext.Actor actor = mock(AssetActorContext.Actor.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);

    @BeforeEach
    void returnOneRowOverLimit() {
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), any(Object[].class)))
                .thenReturn(Collections.nCopies(10001, new Object()));
    }

    @AfterEach
    void noSuccessfulExportAudit() {
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void assetHistoryAndCustody() {
        var timeline = new AssetTimelineReportService(access, db, clock);
        var movements = new AssetMovementReportService(access, db, clock);
        var custody = new AssetCustodyReportService(access, db, clock);
        var inbound = new AssetMovementReportService.Filter(AssetMovementReportService.Kind.INBOUND, START, END, 1L);
        var all = new AssetCustodyReportService.Filter(null, null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> timeline.export(actor, new AssetTimelineReportService.Filter(1, null)))
                .isInstanceOf(AssetTimelineReportService.ExportLimit.class);
        assertThatThrownBy(() -> movements.export(actor, inbound))
                .isInstanceOf(AssetMovementReportService.ExportLimit.class);
        assertThatThrownBy(() -> custody.export(actor, all)).isInstanceOf(AssetCustodyReportService.ExportLimit.class);
    }

    @Test
    void lossScrapAndExceptions() {
        var master = mock(AssetMasterDataPort.class);
        when(master.currentZone()).thenReturn(ZoneOffset.UTC);
        var scrap = new ScrapDispositionReportService(access, db, clock, master);
        var loss = new LossReportService(access, db, clock);
        var exceptions = new BusinessExceptionReportService(access, db, clock);
        var kind = BusinessExceptionReportService.Kind.PROXY_CONFIRMATION;
        assertThatThrownBy(() -> scrap.export(actor, new ScrapDispositionReportService.Filter(null, null)))
                .isInstanceOf(ScrapDispositionReportService.ExportLimit.class);
        assertThatThrownBy(() -> loss.export(actor, new LossReportService.Filter(null, null)))
                .isInstanceOf(LossReportService.ExportLimit.class);
        assertThatThrownBy(() -> exceptions.export(actor, new BusinessExceptionReportService.Filter(kind, null, null)))
                .isInstanceOf(BusinessExceptionReportService.ExportLimit.class);
    }

    @Test
    void inventoryExportsPreserveTheirOwnErrorContracts() {
        var sealed = new SealedInventoryReportService(access, db, clock);
        var late = new InventoryLateReportService(access, db, clock);
        var operations = new OperationsReportService(access, db, clock);
        assertThatThrownBy(() -> sealed.export(actor, START, END))
                .isInstanceOf(SealedInventoryReportService.ExportLimit.class);
        assertThatThrownBy(() -> sealed.exportTraceability(actor, START, END))
                .isInstanceOf(SealedInventoryReportService.ExportLimit.class);
        assertThatThrownBy(() -> late.export(actor, new InventoryLateReportService.Filter(null, null)))
                .isInstanceOf(InventoryLateReportService.ExportLimit.class);
        assertThatThrownBy(() -> operations.exportInventory(actor, START, END))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("REPORT_EXPORT_LIMIT");
    }

    @Test
    void repairWindowAndCostVisibilityCannotBypassLimit() {
        var costs = mock(RepairCostAccess.class);
        var repairs = new RepairOperationsReportService(access, costs, db, clock);
        for (var kind : RepairOperationsReportService.Kind.values()) {
            var year = new RepairOperationsReportService.Filter(kind, START, END, null);
            assertThat(year.valid()).isTrue();
            assertThat(new RepairOperationsReportService.Filter(kind, START, END.plusDays(1), null).valid()).isFalse();
            assertThat(new RepairOperationsReportService.Filter(kind, END, END, null).valid()).isFalse();
            assertThatThrownBy(() -> repairs.export(actor, year))
                    .isInstanceOf(RepairOperationsReportService.ExportLimit.class);
        }
        verify(costs).mayReadReportCosts();
    }

    @Test
    void summaryRejectsPartialProgressAndOverflowAfterAddingQualityRows() {
        var sealed = mock(SealedInventoryReportService.class);
        var assets = mock(AssetCustodyReportService.class);
        var summary = new ReportSummaryCsvService(sealed, assets, mock(AssetMovementReportService.class), access, db);
        when(sealed.progress(null, 10000)).thenReturn(new SealedInventoryReportService.ProgressPage(List.of(), "7"));
        var groups = Collections.nCopies(9998, new AssetCustodyReportService.Group("1", "g", 1));
        var quality = new AssetCustodyReportService.CustodyQuality(1, 1, 0);
        when(assets.distribution()).thenReturn(new AssetCustodyReportService.Distribution(groups,
                List.of(), List.of(), quality));
        assertThatThrownBy(() -> summary.inventoryProgress(actor)).isInstanceOf(ReportSummaryCsvService.ExportLimit.class);
        assertThatThrownBy(() -> summary.assetDistribution(actor)).isInstanceOf(ReportSummaryCsvService.ExportLimit.class);
    }
}
