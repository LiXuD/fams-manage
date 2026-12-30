package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class ReportValueBoundaryTest {
    @Test
    void absentExportValueIsEmptyAndZeroLimitNeverScansLoans() {
        String cell = ReflectionTestUtils.invokeMethod(OperationsReportService.class, "csv", (Object) null);
        assertThat(cell).isEmpty();
        var db = mock(JdbcTemplate.class);
        var loans = new OverdueLoanReportService(null, db, Clock.systemUTC());
        List<?> result = ReflectionTestUtils.invokeMethod(loans, "query", null, null, 0, Instant.EPOCH);
        assertThat(result).isEmpty();
        verifyNoInteractions(db);
    }
}
