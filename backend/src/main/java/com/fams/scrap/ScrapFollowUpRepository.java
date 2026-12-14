package com.fams.scrap;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Repository;

/** Reads the rows that guard scrap follow-up transitions inside the caller's transaction. */
@Repository
@Profile("fams-product")
class ScrapFollowUpRepository {
    record Correction(long requestId, long assetId, long version, long assetVersion, long lockVersion,
            String status, long targetLocationId, long targetLocationVersion, long ownershipVersion,
            Instant createdAt) {}

    record Reversal(long requestId, long assetId, long version, long assetVersion, String status,
            long targetLocationId, long targetLocationVersion, long ownershipVersion,
            Long processorAccountId, Instant createdAt) {}

    record Recovery(long requestId, long assetId, long version, long assetVersion, String status,
            long targetLocationId, long targetLocationVersion, long ownershipVersion,
            Long processorAccountId, long temporaryLocationId, Instant foundAt) {}

    private final JdbcTemplate db;

    ScrapFollowUpRepository(JdbcTemplate db) {
        this.db = db;
    }

    Optional<Correction> lockCorrection(long id) {
        return db.query("""
                SELECT request_id,asset_id,version,asset_version,lock_version,correction_status,
                    target_location_id,target_location_version,ownership_version,created_at
                FROM fams_scrap_correction WHERE id=? FOR UPDATE
                """, (row, index) -> new Correction(row.getLong("request_id"), row.getLong("asset_id"),
                row.getLong("version"), row.getLong("asset_version"), row.getLong("lock_version"),
                row.getString("correction_status"), row.getLong("target_location_id"),
                row.getLong("target_location_version"), row.getLong("ownership_version"),
                instant(row, "created_at")), id).stream().findFirst();
    }

    List<Long> lockCorrectionProcessors(long id) {
        return db.queryForList("SELECT processor_account_id FROM fams_scrap_correction WHERE id=? FOR UPDATE",
                Long.class, id);
    }

    Optional<String> lockRequestStatus(long id) {
        return db.queryForList("SELECT request_status FROM fams_scrap_request WHERE id=? FOR UPDATE",
                String.class, id).stream().findFirst();
    }

    Optional<Long> reversalRequestId(long id) {
        return db.queryForList("SELECT request_id FROM fams_scrap_reversal WHERE id=?", Long.class, id)
                .stream().findFirst();
    }

    Optional<Reversal> lockReversal(long id) {
        return db.query("""
                SELECT request_id,asset_id,version,asset_version,reversal_status,target_location_id,
                    target_location_version,ownership_version,processor_account_id,created_at
                FROM fams_scrap_reversal WHERE id=? FOR UPDATE
                """, (row, index) -> new Reversal(row.getLong("request_id"), row.getLong("asset_id"),
                row.getLong("version"), row.getLong("asset_version"), row.getString("reversal_status"),
                row.getLong("target_location_id"), row.getLong("target_location_version"),
                row.getLong("ownership_version"), row.getObject("processor_account_id", Long.class),
                instant(row, "created_at")), id).stream().findFirst();
    }

    Optional<Long> recoveryRequestId(long id) {
        return db.queryForList("SELECT request_id FROM fams_scrap_recovery WHERE id=?", Long.class, id)
                .stream().findFirst();
    }

    Optional<Recovery> lockRecovery(long id) {
        return db.query("""
                SELECT request_id,asset_id,version,asset_version,recovery_status,target_location_id,
                    target_location_version,ownership_version,processor_account_id,temporary_location_id,found_at
                FROM fams_scrap_recovery WHERE id=? FOR UPDATE
                """, (row, index) -> new Recovery(row.getLong("request_id"), row.getLong("asset_id"),
                row.getLong("version"), row.getLong("asset_version"), row.getString("recovery_status"),
                row.getLong("target_location_id"), row.getLong("target_location_version"),
                row.getLong("ownership_version"), row.getObject("processor_account_id", Long.class),
                row.getLong("temporary_location_id"), instant(row, "found_at")), id).stream().findFirst();
    }

    Optional<String> lockExecutedSource(long requestId) {
        return db.queryForList("SELECT source_type FROM fams_scrap_request"
                + " WHERE id=? AND request_status='EXECUTED' FOR UPDATE", String.class, requestId)
                .stream().findFirst();
    }

    boolean lockExecutedRequest(long requestId) {
        return !db.queryForList("SELECT id FROM fams_scrap_request WHERE id=? AND request_status='EXECUTED'"
                + " FOR UPDATE", Long.class, requestId).isEmpty();
    }

    boolean lockDisposition(long requestId, String status) {
        return !db.queryForList("SELECT request_id FROM fams_scrap_disposition WHERE request_id=?"
                + " AND disposition_status=? FOR UPDATE", Long.class, requestId, status).isEmpty();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Object value = JdbcUtils.getResultSetValue(row, row.findColumn(column));
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.toInstant(ZoneOffset.UTC);
        }
        throw new SQLException("Expected a non-null timestamp in column " + column);
    }
}
