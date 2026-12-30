package com.fams.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

class PersistenceRulesTest {
    @Test
    void lockContentionRetriesOnceAndPropagatesTheLastFailure() {
        var calls = new AtomicInteger();
        var first = new CannotAcquireLockException("first");
        var last = new CannotAcquireLockException("last");
        var failure = assertThrows(CannotAcquireLockException.class, () -> LockRetry.retry(() -> {
            throw calls.incrementAndGet() == 1 ? first : last;
        }));
        assertSame(last, failure);
        assertEquals(2, calls.get());
    }

    @Test
    void anUnrelatedWriteFailureIsNeverRetried() {
        var calls = new AtomicInteger();
        assertThrows(DataIntegrityViolationException.class, () -> LockRetry.retry(() -> {
            calls.incrementAndGet();
            throw new DataIntegrityViolationException("constraint");
        }));
        assertEquals(1, calls.get());
    }

    @Test
    void timeDecodingDistinguishesAbsentColumnsFromRequiredValues() throws SQLException {
        var row = mock(ResultSet.class);
        when(row.findColumn("happened_at")).thenReturn(1);
        assertNull(JdbcTimes.nullableInstant(row, "happened_at"));
        assertThrows(SQLException.class, () -> JdbcTimes.requiredInstant(row, "happened_at"));
        when(row.getObject(1)).thenReturn("not a time");
        assertThrows(SQLException.class, () -> JdbcTimes.requiredInstant(row, "happened_at"));
    }

    @Test
    void driverShapesKeepUtcAndHistoricalWireValues() throws SQLException {
        var instant = Instant.parse("2026-12-20T04:05:06.789Z");
        var local = LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
        var timestamp = Timestamp.from(instant);
        var row = mock(ResultSet.class);
        when(row.findColumn("time")).thenReturn(1);
        when(row.getObject(1)).thenReturn(local);
        assertEquals(instant, JdbcTimes.requiredInstant(row, "time"));
        assertEquals(instant, JdbcTimes.nullableInstant(row, "time"));
        assertEquals(instant.toString(), JdbcTimes.timeValue(timestamp));
        assertEquals(instant.toString(), JdbcTimes.snapshotValue(local));
        assertNull(JdbcTimes.timeValue(null));
        assertEquals("legacy", JdbcTimes.snapshotValue("legacy"));
    }
}
