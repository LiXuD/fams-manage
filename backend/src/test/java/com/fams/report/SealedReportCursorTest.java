package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.auth.AssetLedgerExportAccess;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class SealedReportCursorTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetLedgerExportAccess access = mock(AssetLedgerExportAccess.class);
    private final SealedInventoryReportService service = new SealedInventoryReportService(access, db, Clock.systemUTC());

    @Test
    void missingTaskIsCheckedAfterAuthorizationWithoutAuditWrite() {
        var actor = mock(AssetActorContext.Actor.class);
        assertThat(service.exportExecutors(actor, 1)).isNull();
        verify(access).requireReportExport(actor);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void sealedCursorExcludesLookahead() {
        var first = new SealedInventoryReportService.Task("8", "a", Instant.EPOCH, 2, 2, 0, 0, 0);
        var second = new SealedInventoryReportService.Task("6", "b", Instant.EPOCH, 2, 2, 0, 0, 0);
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<SealedInventoryReportService.Task>>any(),
                any(Object[].class))).thenReturn(List.of(first, second));
        var from = LocalDate.of(2026, 1, 1);
        var page = service.list(from, from.plusDays(1), null, 1);
        assertThat(page.items()).containsExactly(first);
        assertThat(page.nextBefore()).isEqualTo("8");
    }

    @Test
    void activeCursorExcludesLookahead() {
        var first = new SealedInventoryReportService.Progress("5", "a", "READY", Instant.EPOCH, 2, 0);
        var second = new SealedInventoryReportService.Progress("3", "b", "READY", Instant.EPOCH, 2, 0);
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<SealedInventoryReportService.Progress>>any(),
                any(Object[].class))).thenReturn(List.of(first, second));
        var page = service.progress(null, 1);
        assertThat(page.items()).containsExactly(first);
        assertThat(page.nextBefore()).isEqualTo("5");
    }
}
