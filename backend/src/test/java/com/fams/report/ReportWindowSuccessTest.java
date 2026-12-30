package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportWindowSuccessTest {
    private final AssetActorContext actors = mock(AssetActorContext.class);
    private final SealedInventoryReportService reports = mock(SealedInventoryReportService.class);
    private final SealedInventoryReportController sealed = new SealedInventoryReportController(actors, reports);

    @Test
    void fullLeapYearAcceptedByAllSixEndpointsAndNeverCached() {
        var from = LocalDate.of(2024, 1, 1);
        var end = LocalDate.of(2025, 1, 1);
        var discovery = new ExceptionDiscoveryReportController(actors, mock(ExceptionDiscoveryReportService.class));
        var responses = List.of(sealed.list(from, end, null, 20), sealed.traceability(from, end, null, 20),
                sealed.export(from, end), sealed.exportTraceability(from, end),
                discovery.summary(from, end), discovery.export(from, end));
        assertThat(responses).allSatisfy(response -> {
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        });
        verify(actors, times(6)).requireAssetAdmin();
    }

    @Test
    void missingExecutorBreakdownReturnsNotFoundForDetailAndExport() {
        assertThat(sealed.executors(1).getStatusCode().value()).isEqualTo(404);
        assertThat(sealed.exportExecutors(1).getStatusCode().value()).isEqualTo(404);
        var detail = mock(SealedInventoryReportService.ExecutorBreakdown.class);
        when(reports.executors(1)).thenReturn(detail);
        when(reports.exportExecutors(null, 1)).thenReturn("csv");
        assertThat(sealed.executors(1).getBody()).isSameAs(detail);
        assertThat(sealed.exportExecutors(1).getBody()).isEqualTo("csv");
    }
}
