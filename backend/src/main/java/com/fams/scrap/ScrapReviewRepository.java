package com.fams.scrap;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Repository;

/** Transactional reads for transitions on the scrap request and its disposition. */
@Repository
@Profile("fams-product")
class ScrapReviewRepository {
    record Request(long id, long assetId, long creatorAccountId, Long processorAccountId, String sourceType,
            Long sourceBusinessId, Long sourceItemId, String initialBatchId, Integer initialSheetRow,
            String sourceSnapshotJson, String requestStatus, String decisionSnapshotJson, String executionSnapshotJson,
            long assetVersion, long ownershipVersion, long version, Instant updatedAt) {}

    record Disposition(long processorAccountId, String status, long version) {}

    record InitialFactoryProof(long roundId, long version, String providerName, Instant dispatchedAt,
            String method, Instant occurredAt) {}

    private final JdbcTemplate db;

    ScrapReviewRepository(JdbcTemplate db) {
        this.db = db;
    }

    Request lockRequest(long id) {
        return db.query("""
                SELECT id,asset_id,creator_account_id,processor_account_id,source_type,source_business_id,
                    source_item_id,initial_batch_id,initial_sheet_row,source_snapshot_json,request_status,
                    decision_snapshot_json,execution_snapshot_json,asset_version,ownership_version,version,updated_at
                FROM fams_scrap_request WHERE id=? FOR UPDATE
                """, (row, index) -> new Request(row.getLong("id"), row.getLong("asset_id"),
                row.getLong("creator_account_id"), row.getObject("processor_account_id", Long.class),
                row.getString("source_type"), row.getObject("source_business_id", Long.class),
                row.getObject("source_item_id", Long.class), row.getString("initial_batch_id"),
                row.getObject("initial_sheet_row", Integer.class), row.getString("source_snapshot_json"),
                row.getString("request_status"), row.getString("decision_snapshot_json"),
                row.getString("execution_snapshot_json"), row.getLong("asset_version"),
                row.getLong("ownership_version"), row.getLong("version"), instant(row, "updated_at")),
                id).stream().findFirst().orElse(null);
    }

    List<Long> lockProcessors(long requestId) {
        return db.queryForList("SELECT processor_account_id FROM fams_scrap_request WHERE id=? FOR UPDATE",
                Long.class, requestId);
    }

    Disposition lockDisposition(long requestId) {
        return db.query("""
                SELECT processor_account_id,disposition_status,version
                FROM fams_scrap_disposition WHERE request_id=? FOR UPDATE
                """, (row, index) -> new Disposition(row.getLong("processor_account_id"),
                row.getString("disposition_status"), row.getLong("version")), requestId)
                .stream().findFirst().orElse(null);
    }

    InitialFactoryProof lockInitialFactoryProof(Request request) {
        return db.query("""
                SELECT f.id AS round_id,f.version,f.provider_name,f.dispatched_at,d.method,d.occurred_at
                FROM fams_initial_factory_disposition d JOIN fams_repair_factory_round f ON f.id=d.round_id
                JOIN fams_repair_request r ON r.id=f.repair_id
                WHERE d.id=? AND r.id=? AND f.asset_id=? AND r.initial_batch_id=? AND r.initial_sheet_row=?
                  AND f.initial_source AND f.round_status='DISPATCHED' AND f.received_at IS NULL
                FOR UPDATE
                """, (row, index) -> new InitialFactoryProof(row.getLong("round_id"), row.getLong("version"),
                row.getString("provider_name"), instant(row, "dispatched_at"), row.getString("method"),
                instant(row, "occurred_at")), request.sourceItemId(), request.sourceBusinessId(),
                request.assetId(), request.initialBatchId(), request.initialSheetRow()).stream().findFirst().orElse(null);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Object value = JdbcUtils.getResultSetValue(row, row.findColumn(column));
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return ((LocalDateTime) value).toInstant(ZoneOffset.UTC);
    }
}
