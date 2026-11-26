package com.fams.repair;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Repository;

/** Storage of factory authorization facts, queried in the caller's repair transaction. */
@Repository
@Profile("fams-product")
class RepairFactoryScopeRepository {
    record Scope(long id, long repairId, String scopeStatus, String allowedMethod, String requestSnapshotJson,
            String requestReason, long requestedBy, Instant requestedAt, String decisionSnapshotJson,
            String decisionReason, Long decidedBy, Instant decidedAt, long version, Long pendingRepairId,
            String costPolicy, BigDecimal costLimit) {}

    private static final String COLUMNS = """
            SELECT id,repair_id,scope_status,allowed_method,request_snapshot_json,request_reason,requested_by,
                requested_at,decision_snapshot_json,decision_reason,decided_by,decided_at,version,
                pending_repair_id,cost_policy,cost_limit
            FROM fams_repair_factory_scope
            """;
    private static final RowMapper<Scope> SCOPE = (row, index) -> new Scope(
            row.getLong("id"), row.getLong("repair_id"), row.getString("scope_status"),
            row.getString("allowed_method"), row.getString("request_snapshot_json"),
            row.getString("request_reason"), row.getLong("requested_by"), instant(row, "requested_at"),
            row.getString("decision_snapshot_json"), row.getString("decision_reason"),
            row.getObject("decided_by", Long.class), instant(row, "decided_at"), row.getLong("version"),
            row.getObject("pending_repair_id", Long.class), row.getString("cost_policy"),
            row.getBigDecimal("cost_limit"));

    private final JdbcTemplate db;

    RepairFactoryScopeRepository(JdbcTemplate db) {
        this.db = db;
    }

    Scope lockLatest(long repairId, String status) {
        return db.query(COLUMNS + " WHERE repair_id=? AND scope_status=? ORDER BY id DESC LIMIT 1 FOR UPDATE",
                SCOPE, repairId, status).stream().findFirst().orElse(null);
    }

    Scope find(long repairId, long scopeId) {
        return db.queryForObject(COLUMNS + " WHERE id=? AND repair_id=?", SCOPE, scopeId, repairId);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Object value = JdbcUtils.getResultSetValue(row, row.findColumn(column));
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return value == null ? null : ((LocalDateTime) value).toInstant(ZoneOffset.UTC);
    }
}
