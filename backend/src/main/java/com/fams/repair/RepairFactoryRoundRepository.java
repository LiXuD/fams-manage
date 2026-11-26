package com.fams.repair;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Repository;

/** Round facts used by the factory workflow and its private response projections. */
@Repository
@Profile("fams-product")
class RepairFactoryRoundRepository {
    record Round(long id, long repairId, long assetId, long scopeId, Long dispatchScopeId, int roundNumber,
            String roundStatus, String providerName, String serviceContact, String servicePhone,
            LocalDate expectedReturnDate, String fault, String originalIdentityJson, long createdBy,
            Instant createdAt, Instant dispatchedAt, Long dispatchedBy, String dispatchEvidence,
            Instant receivedAt, Long receivedBy, Long receiveLocationId, Long receiveLocationVersion,
            String conditionResult, String treatmentResult, BigDecimal actualCost, String cancelReason,
            long version) {}

    private static final String COLUMNS = """
            SELECT id,repair_id,asset_id,scope_id,dispatch_scope_id,round_number,round_status,provider_name,
                service_contact,service_phone,expected_return_date,fault,original_identity_json,created_by,
                created_at,dispatched_at,dispatched_by,dispatch_evidence,received_at,received_by,
                receive_location_id,receive_location_version,condition_result,treatment_result,actual_cost,
                cancel_reason,version
            FROM fams_repair_factory_round
            """;
    private static final RowMapper<Round> ROUND = (row, index) -> new Round(
            row.getLong("id"), row.getLong("repair_id"), row.getLong("asset_id"), row.getLong("scope_id"),
            row.getObject("dispatch_scope_id", Long.class), row.getInt("round_number"), row.getString("round_status"),
            row.getString("provider_name"), row.getString("service_contact"), row.getString("service_phone"),
            row.getObject("expected_return_date", LocalDate.class), row.getString("fault"),
            row.getString("original_identity_json"), row.getLong("created_by"), instant(row, "created_at"),
            instant(row, "dispatched_at"), row.getObject("dispatched_by", Long.class), row.getString("dispatch_evidence"),
            instant(row, "received_at"), row.getObject("received_by", Long.class),
            row.getObject("receive_location_id", Long.class), row.getObject("receive_location_version", Long.class),
            row.getString("condition_result"), row.getString("treatment_result"), row.getBigDecimal("actual_cost"),
            row.getString("cancel_reason"), row.getLong("version"));

    private final JdbcTemplate db;

    RepairFactoryRoundRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<Round> list(long repairId, int size, long offset) {
        return db.query(COLUMNS + " WHERE repair_id=? ORDER BY id DESC LIMIT ? OFFSET ?", ROUND,
                repairId, size, offset);
    }

    Round lock(long repairId, long roundId) {
        return db.query(COLUMNS + " WHERE repair_id=? AND id=? FOR UPDATE", ROUND,
                repairId, roundId).stream().findFirst().orElse(null);
    }

    Round lockActive(long repairId) {
        return db.query(COLUMNS + " WHERE repair_id=? AND round_status IN ('PENDING_DISPATCH','DISPATCHED') FOR UPDATE",
                ROUND, repairId).stream().findFirst().orElse(null);
    }

    Long lockLatestId(long repairId) {
        return db.queryForList("SELECT id FROM fams_repair_factory_round WHERE repair_id=?"
                + " ORDER BY id DESC LIMIT 1 FOR UPDATE", Long.class, repairId).stream().findFirst().orElse(null);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Object value = JdbcUtils.getResultSetValue(row, row.findColumn(column));
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return value == null ? null : ((LocalDateTime) value).toInstant(ZoneOffset.UTC);
    }
}
