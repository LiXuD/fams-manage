package com.fams.repair;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Repository;

/** Repair-owned replacement facts and proof of the disposition of the original asset. */
@Repository
@Profile("fams-product")
class RepairFactoryReplacementRepository {
    record Replacement(long id, String sourceId, long originalAssetId, long replacementAssetId,
            String originalDisposition, Instant observedAt, Instant recordedAt, String evidenceIdsJson) {}

    record ReplacementWrite(UUID sourceId, long repairId, long roundId, long originalAssetId,
            long replacementAssetId, String inboundReceiptId, String originalDisposition, Instant observedAt,
            String evidenceIdsJson, String snapshotJson, long recordedBy, Instant recordedAt) {}

    record ScrapProof(long roundVersion, String provider, Instant dispatchedAt, String originalDisposition,
            Instant observedAt, long recordedBy, String evidenceIdsJson) {}

    private final JdbcTemplate db;

    RepairFactoryReplacementRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<Replacement> list(long repairId, long roundId) {
        return db.query("""
                SELECT id,source_id,original_asset_id,replacement_asset_id,original_disposition,
                    observed_at,recorded_at,evidence_ids_json
                FROM fams_repair_factory_replacement WHERE repair_id=? AND round_id=?
                """, (row, index) -> new Replacement(row.getLong("id"), row.getString("source_id"),
                row.getLong("original_asset_id"), row.getLong("replacement_asset_id"),
                row.getString("original_disposition"), instant(row, "observed_at"), instant(row, "recorded_at"),
                row.getString("evidence_ids_json")), repairId, roundId);
    }

    boolean existsForRound(long roundId) {
        return !db.queryForList("SELECT id FROM fams_repair_factory_replacement WHERE round_id=?",
                Long.class, roundId).isEmpty();
    }

    boolean lockDestroyedOriginal(long repairId, long roundId) {
        return !db.queryForList("SELECT id FROM fams_repair_factory_replacement"
                + " WHERE repair_id=? AND round_id=? AND original_disposition='FACTORY_DESTROYED' FOR UPDATE",
                Long.class, repairId, roundId).isEmpty()
                || !db.queryForList("""
                        SELECT d.id FROM fams_initial_factory_disposition d
                        JOIN fams_repair_factory_round r ON r.id=d.round_id
                        WHERE r.repair_id=? AND r.id=? FOR UPDATE
                        """, Long.class, repairId, roundId).isEmpty();
    }

    ScrapProof lockScrapProof(long repairId, long roundId, long replacementId, long assetId) {
        return db.query("""
                SELECT r.version,r.provider_name,r.dispatched_at,p.original_disposition,p.observed_at,
                    p.recorded_by,p.evidence_ids_json
                FROM fams_repair_factory_round r
                JOIN fams_repair_factory_replacement p ON p.repair_id=r.repair_id AND p.round_id=r.id
                WHERE r.repair_id=? AND r.id=? AND r.asset_id=? AND r.round_status='DISPATCHED'
                    AND r.received_at IS NULL AND p.id=? AND p.original_asset_id=r.asset_id
                    AND p.original_disposition IN ('FACTORY_RETAINED','FACTORY_DESTROYED') FOR UPDATE
                """, (row, index) -> new ScrapProof(row.getLong("version"), row.getString("provider_name"),
                instant(row, "dispatched_at"), row.getString("original_disposition"), instant(row, "observed_at"),
                row.getLong("recorded_by"), row.getString("evidence_ids_json")),
                repairId, roundId, assetId, replacementId).stream().findFirst().orElse(null);
    }

    long insert(ReplacementWrite write) {
        db.update("""
                INSERT INTO fams_repair_factory_replacement
                    (source_id,repair_id,round_id,original_asset_id,replacement_asset_id,inbound_receipt_id,
                    original_disposition,observed_at,evidence_ids_json,snapshot_json,recorded_by,recorded_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, write.sourceId().toString(), write.repairId(), write.roundId(), write.originalAssetId(),
                write.replacementAssetId(), write.inboundReceiptId(), write.originalDisposition(),
                write.observedAt(), write.evidenceIdsJson(), write.snapshotJson(), write.recordedBy(),
                write.recordedAt());
        return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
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
