package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.auth.AssetLedgerExportAccess;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class TagCoverageExportTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetLedgerExportAccess access = mock(AssetLedgerExportAccess.class);
    private final TagCoverageReportService reports =
            new TagCoverageReportService(access, db, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    private final AssetActorContext.Actor actor =
            new AssetActorContext.Actor(1, "admin", false, false, "ASSET_ADMIN", "request");

    @Test
    void exportDistinguishesMissingTagFromMissingEvidenceAndCountsBothProofTypes() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString("id")).thenReturn("1", "2", "3", "4");
        when(row.getString("tag_version")).thenReturn(null, "3", "4", "5");
        var time = Timestamp.from(Instant.EPOCH);
        when(row.getTimestamp("confirmed_at")).thenReturn(null, null, time, null);
        when(row.getTimestamp("recognized_at")).thenReturn(null, null, null, time);
        doAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(1);
            return List.of(mapper.mapRow(row, 0), mapper.mapRow(row, 1), mapper.mapRow(row, 2), mapper.mapRow(row, 3));
        }).when(db).query(contains("ORDER BY a.id"), ArgumentMatchers.<RowMapper<?>>any(), eq(10001));

        assertThat(reports.export(actor)).endsWith("\"1\",,,\"\",\"\",\"NO_TAG\"\r\n"
                + "\"2\",\"3\",,\"\",\"\",\"EVIDENCE_MISSING\"\r\n"
                + "\"3\",\"4\",,\"1970-01-01T00:00:00Z\",\"\",\"COVERED\"\r\n"
                + "\"4\",\"5\",,\"\",\"1970-01-01T00:00:00Z\",\"COVERED\"\r\n");
        verify(access).requireReportExport(actor);
        verify(db).update(contains("OPERATIONS_REPORT_EXPORTED"), eq("request"), eq(1L), eq("ASSET_ADMIN"),
                eq(time), eq(4), eq(2L));
    }

    @Test
    void excessRowsDoNotProduceSuccessAudit() {
        doReturn(Collections.nCopies(10001, null)).when(db)
                .query(contains("ORDER BY a.id"), ArgumentMatchers.<RowMapper<?>>any(), eq(10001));
        assertThatThrownBy(() -> reports.export(actor)).isInstanceOf(TagCoverageReportService.ExportLimit.class);
        verify(db, never()).update(contains("OPERATIONS_REPORT_EXPORTED"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"0999-12-31,1000-01-01", "9999-12-31,+10000-01-01",
            "2024-01-01,2024-01-01", "2024-01-01,2025-01-02"})
    void bothReportFamiliesRejectInvalidDatesBeforeQuery(LocalDate from, LocalDate end) {
        var actors = mock(AssetActorContext.class);
        var inventory = mock(SealedInventoryReportService.class);
        var discovery = mock(ExceptionDiscoveryReportService.class);
        var sealed = new SealedInventoryReportController(actors, inventory);
        var exceptions = new ExceptionDiscoveryReportController(actors, discovery);
        var responses = List.of(sealed.list(from, end, null, 20), sealed.export(from, end),
                sealed.traceability(from, end, null, 20), sealed.exportTraceability(from, end),
                exceptions.summary(from, end), exceptions.export(from, end));
        assertThat(responses).allSatisfy(response -> assertThat(response.getStatusCode().value()).isEqualTo(400));
        verifyNoInteractions(inventory, discovery);
    }

    @Test
    void leapYearIsWithinTheInclusiveDurationLimit() {
        assertThat(ReportWindow.validWindow(LocalDate.of(2024, 1, 1), LocalDate.of(2025, 1, 1))).isTrue();
    }
}
