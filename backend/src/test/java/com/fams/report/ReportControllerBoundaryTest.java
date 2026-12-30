package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ReportControllerBoundaryTest {
    private final AssetActorContext actors = mock(AssetActorContext.class);
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate END = FROM.plusDays(1);

    @Test
    void onlyKnownExportLimitMapsToUnprocessableContent() {
        var reports = mock(OperationsReportService.class);
        var controller = new OperationsReportController(actors, reports);
        assertThat(controller.summary(FROM, FROM).getStatusCode().value()).isEqualTo(400);
        assertThat(controller.export(FROM, FROM).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(reports);
        var other = new IllegalArgumentException("unknown");
        var unavailable = new IllegalStateException("REPORT_EXPORT_LIMIT");
        when(reports.exportInventory(null, FROM, END))
                .thenThrow(new IllegalArgumentException("REPORT_EXPORT_LIMIT"), other, unavailable);
        var limited = controller.export(FROM, END);
        assertThat(limited.getStatusCode().value()).isEqualTo(422);
        assertThat(limited.getBody()).isEqualTo("REPORT_EXPORT_LIMIT");
        assertThatThrownBy(() -> controller.export(FROM, END)).isSameAs(other);
        assertThatThrownBy(() -> controller.export(FROM, END)).isSameAs(unavailable);
    }

    @Test
    void movementCursorMustBePairedAndInsideTheHalfOpenWindow() {
        var reports = mock(AssetMovementReportService.class);
        var controller = new AssetMovementReportController(actors, reports);
        var kind = AssetMovementReportService.Kind.INBOUND;
        var valid = new AssetMovementReportController.Filters(kind, FROM, END, null);
        var invalid = new AssetMovementReportController.Filters(kind, END, FROM, null);
        var start = Instant.parse("2026-01-01T00:00:00Z");
        var rejected = java.util.List.of(controller.list(invalid, null, null, 20), controller.export(invalid),
                controller.list(valid, null, 1L, 20), controller.list(valid, start, null, 20),
                controller.list(valid, start.minusMillis(1), 1L, 20),
                controller.list(valid, start.plusSeconds(86400), 1L, 20));
        assertThat(rejected).allMatch(response -> response.getStatusCode().value() == 400);
        verifyNoInteractions(reports);
        assertThat(controller.list(valid, start, 1L, 20).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void repairFailuresPreserveCorrelationWithoutPublishingCounts() {
        var reports = mock(RepairOperationsReportService.class);
        var controller = new RepairOperationsReportController(actors, reports);
        var kind = RepairOperationsReportService.Kind.INTERNAL;
        var invalid = new RepairOperationsReportController.Filters(kind, FROM, FROM, null);
        assertThat(controller.export(invalid).getStatusCode().value()).isEqualTo(400);
        var request = new MockHttpServletRequest();
        assertThat(controller.forbidden(request).getBody().getRequestId()).isNotNull();
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        var denied = controller.forbidden(request);
        assertThat(denied.getStatusCode().value()).isEqualTo(403);
        assertThat(denied.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(denied.getBody().getRequestId()).isEqualTo(id);
        verifyNoInteractions(reports);
    }
}
