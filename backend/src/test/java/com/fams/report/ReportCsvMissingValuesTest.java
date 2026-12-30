package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.auth.AssetLedgerExportAccess;
import com.fams.masterdata.AssetMasterDataPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ReportCsvMissingValuesTest {
    private final AssetLedgerExportAccess access = mock(AssetLedgerExportAccess.class);
    private final AssetActorContext.Actor actor = mock(AssetActorContext.Actor.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    private <T> void rows(List<T> values) {
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<T>>any(), any(Object[].class))).thenReturn(values);
    }

    @Test
    void lostReportDatesRemainInSeparateColumns() {
        rows(List.of(new LossReportService.Row("1", "2", null, null, LossReportService.State.RECOVERED,
                Instant.EPOCH, null, Instant.EPOCH.plusSeconds(5))));
        var service = new LossReportService(access, db, clock);
        assertThat(service.export(actor, new LossReportService.Filter(null, null)))
                .endsWith("1,2,,,RECOVERED,1970-01-01T00:00:00Z,,1970-01-01T00:00:05Z");
    }

    @Test
    void exceptionProcessingTimestampMayBeMissing() {
        rows(List.of(new BusinessExceptionReportService.Row("1", "REPAIR", "2", null, "OPEN", Instant.EPOCH, null),
                new BusinessExceptionReportService.Row("3", "REPAIR", "4", null, "DONE", Instant.EPOCH, Instant.EPOCH)));
        var service = new BusinessExceptionReportService(access, db, clock);
        var filter = new BusinessExceptionReportService.Filter(BusinessExceptionReportService.Kind.PROXY_CONFIRMATION,
                null, null);
        assertThat(service.export(actor, filter)).contains(",2,,OPEN,1970-01-01T00:00:00Z,\r\n")
                .endsWith(",4,,DONE,1970-01-01T00:00:00Z,1970-01-01T00:00:00Z");
    }

    @Test
    void pendingAndWrittenOffAssetsKeepBusinessDateEvenWithoutProcessor() {
        var master = mock(AssetMasterDataPort.class);
        when(master.currentZone()).thenReturn(ZoneOffset.UTC);
        rows(List.of(new ScrapDispositionReportService.Row("1", "2", null, null,
                        ScrapDispositionReportService.State.PENDING_DISPOSITION, LocalDate.of(1970, 1, 2), null),
                new ScrapDispositionReportService.Row("3", "4", null, null,
                        ScrapDispositionReportService.State.LOSS_WRITTEN_OFF, null, Instant.EPOCH)));
        var service = new ScrapDispositionReportService(access, db, clock, master);
        assertThat(service.export(actor, new ScrapDispositionReportService.Filter(null, null)))
                .contains("1,2,,,PENDING_DISPOSITION,1970-01-02,,1970-01-01")
                .endsWith("3,4,,,LOSS_WRITTEN_OFF,,1970-01-01T00:00:00Z,1970-01-01");
    }

    @Test
    void lateObservationWithoutLinkedTaskKeepsBothEmptyColumns() {
        rows(List.of(new InventoryLateReportService.Row("8", "3", null, null, Instant.EPOCH,
                "SAME", InventoryLateReportService.Result.OPEN, null, null)));
        var service = new InventoryLateReportService(access, db, clock);
        assertThat(service.export(actor, new InventoryLateReportService.Filter(null, null)))
                .endsWith("8,3,,,1970-01-01T00:00:00Z,SAME,OPEN,,");
    }

    @Test
    void lastInventoryDateIsOptional() {
        rows(List.of(new AssetCustodyReportService.Row("1", "A", "n", "ACTIVE", "NONE", "STORE",
                        "org", "user", "w", "l", null),
                new AssetCustodyReportService.Row("2", "B", "n", "ACTIVE", "NONE", "STORE",
                        "org", "user", "w", "l", LocalDate.of(2026, 1, 1))));
        var service = new AssetCustodyReportService(access, db, clock);
        var filter = new AssetCustodyReportService.Filter(null, null, null, null, null, null, null, null, null, null);
        assertThat(service.export(actor, filter)).contains("\"l\",\"\"\r\n").endsWith("\"2026-01-01\"");
    }
}
