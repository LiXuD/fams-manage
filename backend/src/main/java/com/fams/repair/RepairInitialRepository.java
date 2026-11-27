package com.fams.repair;

import java.util.Objects;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("fams-product")
class RepairInitialRepository {
    private final JdbcTemplate db;

    RepairInitialRepository(JdbcTemplate db) {
        this.db = db;
    }

    long lockLocationVersion(long id) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT version FROM fams_location WHERE id=? AND status='ACTIVE' FOR SHARE", Long.class, id));
    }

    Source lockSource(long assetId, UUID batch) {
        return db.query("SELECT id,repair_status,version FROM fams_repair_request"
                + " WHERE asset_id=? AND initial_batch_id=? FOR UPDATE",
                (row, index) -> new Source(row.getLong("id"), row.getString("repair_status"), row.getLong("version")),
                assetId, batch.toString()).stream().findFirst().orElse(null);
    }

    int lockReversible(long assetId, long repair, UUID batch) {
        return db.queryForList("""
                SELECT l.id FROM fams_asset_business_lock l
                WHERE l.asset_id=? AND l.lock_version=0 AND l.released_at IS NULL
                AND ((l.business_type='REPAIR' AND l.business_id=? AND l.business_item_id=?)
                  OR (l.business_type='SCRAP' AND l.business_item_id=l.business_id AND EXISTS (
                    SELECT 1 FROM fams_scrap_request s WHERE s.id=l.business_id
                    AND ((s.source_type IN ('REPAIR','FACTORY_REPLACEMENT') AND s.source_business_id=?)
                      OR (s.source_type='LOSS' AND EXISTS (
                        SELECT 1 FROM fams_loss_report r WHERE r.id=s.source_business_id AND r.asset_id=s.asset_id
                        AND r.report_status='CONFIRMED_LOST' AND r.version=0
                        AND JSON_UNQUOTE(JSON_EXTRACT(r.source_snapshot_json,'$.factorySource.repairId'))=CAST(? AS CHAR))))
                    AND s.asset_id=l.asset_id AND s.initial_batch_id=?
                    AND s.request_status='PENDING_ADMIN_DECISION' AND s.version=0)))
                FOR UPDATE
                """, Long.class, assetId, repair, repair, repair, repair, batch.toString()).size();
    }

    boolean hasChangedRound(long repair) {
        return !db.queryForList("SELECT id FROM fams_repair_factory_round WHERE repair_id=?"
                + " AND (version<>0 OR NOT initial_source OR round_status<>'DISPATCHED')",
                Long.class, repair).isEmpty();
    }

    record Source(long id, String status, long version) {}
}
