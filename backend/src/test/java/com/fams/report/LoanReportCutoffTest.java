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
import com.fams.report.OverdueLoanReportService.Row;
import java.time.Clock;
import java.time.LocalDate;
import java.util.stream.LongStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class LoanReportCutoffTest {
    private static final LocalDate DUE = LocalDate.of(2026, 1, 1);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final OverdueLoanReportService service = new OverdueLoanReportService(mock(AssetLedgerExportAccess.class),
            db, Clock.systemUTC());
    private final OverdueLoanReportService.Filter filter = new OverdueLoanReportService.Filter(null, null);

    @Test
    void fullPageWithoutOverdueLoansDoesNotHideOlderMatches() {
        var current = batch(501, 0);
        var late = new Row("250", "2", "D", "E", "F", DUE, DUE.plusDays(1), 1);
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<Row>>any(), any(Object[].class)))
                .thenAnswer(call -> {
                    Long cursor = call.getArgument(7);
                    if (cursor == null) {
                        return current;
                    }
                    assertThat(cursor).isEqualTo(251L);
                    return List.of(late);
                });
        var page = service.list(filter, null, 1);
        assertThat(page.items()).containsExactly(late);
        assertThat(page.nextBefore()).isNull();
    }

    @Test
    void cumulativeLimitSpansMultipleBatches() {
        var actor = mock(AssetActorContext.Actor.class);
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<Row>>any(), any(Object[].class)))
                .thenAnswer(call -> {
                    Long cursor = call.getArgument(7);
                    return batch(cursor == null ? 10251 : cursor, 1);
                });
        assertThatThrownBy(() -> service.export(actor, filter)).isInstanceOf(OverdueLoanReportService.ExportLimit.class);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private List<Row> batch(long before, long days) {
        return LongStream.rangeClosed(1, 250)
                .mapToObj(i -> new Row(Long.toString(before - i), "1", "A", "B", "C", DUE, DUE.plusDays(days), days))
                .toList();
    }
}
