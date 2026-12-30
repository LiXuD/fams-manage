package com.fams.persistence;

import org.springframework.jdbc.support.JdbcUtils;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** FAMS stores UTC wall times. The driver can return a Timestamp or a LocalDateTime. */
public final class JdbcTimes {
    private JdbcTimes() { }

    public static Instant requiredInstant(ResultSet row, String column) throws SQLException {
        Object value = JdbcUtils.getResultSetValue(row, row.findColumn(column));
        if (value instanceof Timestamp || value instanceof LocalDateTime) {
            return instant(value);
        }
        throw new SQLException("Expected a non-null timestamp in column " + column);
    }

    public static Instant nullableInstant(ResultSet row, String column) throws SQLException {
        Object value = JdbcUtils.getResultSetValue(row, row.findColumn(column));
        return value == null ? null : instant(value);
    }

    public static String timeValue(Object value) {
        return value == null ? null : instant(value).toString();
    }

    /** Historical photo snapshots may already contain a serialized value. */
    public static Object snapshotValue(Object value) {
        return value instanceof Timestamp || value instanceof LocalDateTime ? timeValue(value) : value;
    }

    private static Instant instant(Object value) {
        return value instanceof Timestamp timestamp
                ? timestamp.toInstant() : ((LocalDateTime) value).toInstant(ZoneOffset.UTC);
    }
}
