package com.fams.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class JdbcRequiredTimeTest {
    @Test
    void bothDriverRepresentationsPreserveUtcAndMissingValuesFail() throws SQLException {
        var row = mock(ResultSet.class);
        var time = Instant.parse("2026-12-26T16:00:00.123Z");
        when(row.findColumn("created_at")).thenReturn(1);
        when(row.getObject(1)).thenReturn(Timestamp.from(time), LocalDateTime.ofInstant(time, ZoneOffset.UTC),
                null, "wrong type");
        assertThat(JdbcTimes.requiredInstant(row, "created_at")).isEqualTo(time);
        assertThat(JdbcTimes.requiredInstant(row, "created_at")).isEqualTo(time);
        assertThrows(SQLException.class, () -> JdbcTimes.requiredInstant(row, "created_at"));
        assertThrows(SQLException.class, () -> JdbcTimes.requiredInstant(row, "created_at"));
    }
}
