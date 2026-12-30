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
import com.fams.report.InboundTimingReportService.Filter;
import com.fams.report.InboundTimingReportService.Kind;
import com.fams.report.InboundTimingReportService.Row;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class InboundTimingExportBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetLedgerExportAccess access = mock(AssetLedgerExportAccess.class);
    private final AssetActorContext.Actor actor = mock(AssetActorContext.Actor.class);
    private final InboundTimingReportService service = new InboundTimingReportService(access, db, Clock.systemUTC());
    private final Filter filter = new Filter(Kind.CLAIM, null, null);

    @Test
    void overLimitFailsBeforeExportAudit() {
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<Row>>any(), any(Object[].class)))
                .thenReturn(Collections.nCopies(10001, mock(Row.class)));
        assertThatThrownBy(() -> service.export(actor, filter)).isInstanceOf(InboundTimingReportService.ExportLimit.class);
        verify(access).requireReportExport(actor);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void unknownStartAndReversedClockNeverExportNegativeDurations() throws Exception {
        var fact = mock(ResultSet.class);
        when(fact.getString("id")).thenReturn("8", "7");
        when(fact.getString("receipt_id")).thenReturn("11");
        when(fact.getString("stage_result")).thenReturn("DONE");
        when(fact.getTimestamp("started_at")).thenReturn(null, Timestamp.from(Instant.EPOCH.plusSeconds(1)));
        when(fact.getTimestamp("finished_at")).thenReturn(Timestamp.from(Instant.EPOCH));
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<Row>>any(), any(Object[].class))).thenAnswer(call -> {
            RowMapper<Row> mapper = call.getArgument(1);
            return List.of(mapper.mapRow(fact, 0), mapper.mapRow(fact, 1));
        });
        assertThat(service.export(actor, filter)).endsWith("CLAIM,8,,11,,DONE,,1970-01-01T00:00:00Z,\r\n"
                + "CLAIM,7,,11,,DONE,1970-01-01T00:00:01Z,1970-01-01T00:00:00Z,");
    }

    @Test
    void cursorUsesLastReturnedFactInsteadOfLookahead() {
        var first = new Row("8", null, "11", null, "DONE", null, Instant.EPOCH, null);
        var second = new Row("7", null, "11", null, "DONE", null, Instant.EPOCH, null);
        when(db.query(anyString(), ArgumentMatchers.<RowMapper<Row>>any(), any(Object[].class)))
                .thenReturn(List.of(first, second));
        var page = service.list(filter, null, 1);
        assertThat(page.items()).containsExactly(first);
        assertThat(page.nextBefore()).isEqualTo("8");
    }
}
