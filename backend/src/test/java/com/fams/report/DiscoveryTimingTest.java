package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.auth.AssetLedgerExportAccess;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import tools.jackson.databind.ObjectMapper;

class DiscoveryTimingTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ResultSet row = mock(ResultSet.class);
    private final ExceptionDiscoveryReportService service = new ExceptionDiscoveryReportService(
            mock(AssetLedgerExportAccess.class), db, new ObjectMapper(),
            Clock.fixed(START.plusSeconds(600), ZoneOffset.UTC));

    @ParameterizedTest
    @CsvSource({"-1,,", "86400,,", "601,,", "0,300,ON_TIME", "0,301,LATE", "300,,MISSING",
            "301,,PENDING", "600,600,ON_TIME", "300,299,MISSING", "300,601,MISSING"})
    void inventoryUsesHalfOpenWindowAndFiveMinuteThreshold(int occurred, Integer seen, String status)
            throws Exception {
        deliver("FROM fams_inventory_observation");
        when(row.getString("outcome")).thenReturn("CONFLICT_REVIEW");
        when(row.getTimestamp("received_at")).thenReturn(at(occurred));
        when(row.getTimestamp("first_seen")).thenReturn(at(seen));
        checkExport("INVENTORY_CONFLICT", status);
    }

    @ParameterizedTest
    @CsvSource({"-1,,600,", "10,,600,MISSING", "-1,300,300,", "-1,301,600,PENDING", "-1,300,,MISSING",
            "-20,-10,600,MISSING"})
    void loanClockResumesOnlyAfterRecovery(int loss, Integer recovery, Integer end, String status)
            throws Exception {
        deliver("FROM periods p");
        when(row.getObject("due_date", LocalDate.class)).thenReturn(FROM.minusDays(1));
        when(row.getTimestamp("created_at")).thenReturn(at(0));
        when(row.getString("loss_periods")).thenReturn(period(loss, recovery));
        when(row.getTimestamp("period_end")).thenReturn(at(end));
        checkExport("LOAN_OVERDUE", status);
    }

    @ParameterizedTest
    @CsvSource({",,100,ON_TIME", "50,200,100,MISSING", "200,50,100,MISSING", ",100,100,MISSING",
            "0,,100,", "50,200,49,ON_TIME", "10,10,,MISSING"})
    void factoryUsesEarlierOfReceiptAndTodoClosure(Integer receipt, Integer closed, Integer notice, String status)
            throws Exception {
        deliver("FROM fams_repair_factory_round");
        when(row.getObject("expected_return_date", LocalDate.class)).thenReturn(FROM.minusDays(1));
        when(row.getTimestamp("received_at")).thenReturn(at(receipt));
        when(row.getTimestamp("first_seen")).thenReturn(at(notice));
        when(row.getString("followups")).thenReturn(period(0, closed));
        checkExport("FACTORY_OVERDUE", status);
    }

    @Test
    void missingFactoryFollowupDoesNotCreateAnOccurrence() throws Exception {
        deliver("FROM fams_repair_factory_round");
        when(row.getObject("expected_return_date", LocalDate.class)).thenReturn(FROM.minusDays(1));
        checkExport("FACTORY_OVERDUE", null);
    }

    @Test
    void reopenedFollowupMeasuresDelayFromFirstValidPeriod() throws Exception {
        deliver("FROM fams_repair_factory_round");
        when(row.getObject("expected_return_date", LocalDate.class)).thenReturn(FROM.minusDays(1));
        when(row.getTimestamp("first_seen")).thenReturn(at(350));
        String first = period(0, 100);
        String reopened = period(320, null);
        when(row.getString("followups")).thenReturn(first.substring(0, first.length() - 1) + "," + reopened.substring(1));
        checkExport("FACTORY_OVERDUE", "LATE");
    }

    @Test
    void inventoryDifferencesAlsoCountTowardsExportLimit() throws Exception {
        when(row.getString("outcome")).thenReturn("DIFFERENCE_REVIEW");
        when(row.getTimestamp("received_at")).thenReturn(at(0));
        doAnswer(call -> {
            var handler = call.<RowCallbackHandler>getArgument(1);
            for (int index = 0; index < 10001; index++) {
                handler.processRow(row);
            }
            return null;
        }).when(db).query(contains("FROM fams_inventory_observation"), any(RowCallbackHandler.class),
                any(Object[].class));
        var actor = new AssetActorContext.Actor(1, "admin", false, false, "ASSET_ADMIN", "req");
        assertThatThrownBy(() -> service.export(actor, FROM, FROM.plusDays(1)))
                .isInstanceOf(ExceptionDiscoveryReportService.ExportLimit.class);
    }

    private void deliver(String source) throws Exception {
        when(row.getString("id")).thenReturn("7");
        when(row.getString("timezone_id")).thenReturn("UTC");
        doAnswer(call -> {
            call.<RowCallbackHandler>getArgument(1).processRow(row);
            return null;
        }).when(db).query(contains(source), any(RowCallbackHandler.class), any(Object[].class));
    }

    private void checkExport(String kind, String status) {
        String csv = service.export(new AssetActorContext.Actor(1, "admin", false, false, "ASSET_ADMIN", "req"),
                FROM, FROM.plusDays(1));
        if (status == null) {
            assertThat(csv.lines().count()).isEqualTo(1);
        } else {
            assertThat(csv).contains(kind + ",7,").endsWith("," + status + "\r\n");
        }
    }

    private String period(int start, Integer end) {
        return "[{\"since\":\"" + START.plusSeconds(start).atOffset(ZoneOffset.UTC).toLocalDateTime() + "\",\"until\":"
                + (end == null ? "null" : "\"" + START.plusSeconds(end).atOffset(ZoneOffset.UTC).toLocalDateTime() + "\"") + "}]";
    }

    private Timestamp at(Integer seconds) {
        return seconds == null ? null : Timestamp.from(START.plusSeconds(seconds));
    }
}
