package com.fams.scrap;

import com.fams.asset.AssetScrapPort.SourceRow;
import com.fams.business.InitialScrapPort.Opening;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Storage used to publish and withdraw an imported scrap request within the import transaction. */
@Repository
@Profile("fams-product")
class ScrapInitialRepository {
    record Repair(long id, String sourceSnapshotJson) {}

    record FactoryRound(long repairId, long roundId) {}

    record FactoryDispositionSource(long repairId, long roundId, String sourceSnapshotJson) {}

    record RollbackRequest(long id, String sourceType, Long sourceBusinessId, long creatorAccountId,
            String requestStatus, long version) {}

    record OpeningWrite(Opening opening, String sourceType, Long sourceBusinessId, Long sourceItemId,
            String sourceSnapshotJson, Long processorAccountId) {}

    private final JdbcTemplate db;

    ScrapInitialRepository(JdbcTemplate db) {
        this.db = db;
    }

    SourceRow lockStandaloneAsset(long assetId) {
        return db.queryForObject("""
                SELECT id,asset_code,name,serial_number,lifecycle_status,exception_status,card_stage,
                    custody_type,storage_warehouse_id,current_location_id,using_organization_id,
                    responsible_employee_id,department_responsible_employee_id,version
                FROM fams_asset WHERE id=? FOR UPDATE
                """, (row, index) -> new SourceRow(row.getLong("id"), row.getString("asset_code"),
                row.getString("name"), row.getString("serial_number"), row.getString("lifecycle_status"),
                row.getString("exception_status"), row.getString("card_stage"), row.getString("custody_type"),
                row.getObject("storage_warehouse_id", Long.class), row.getObject("current_location_id", Long.class),
                row.getObject("using_organization_id", Long.class), row.getObject("responsible_employee_id", Long.class),
                row.getObject("department_responsible_employee_id", Long.class), row.getLong("version")), assetId);
    }

    boolean lockHasOpenAssetBusiness(long assetId) {
        return !db.queryForList("SELECT id FROM fams_asset_business_lock WHERE asset_id=?"
                + " AND released_at IS NULL FOR UPDATE", Long.class, assetId).isEmpty();
    }

    Repair lockRepair(Opening opening) {
        return db.queryForObject("""
                SELECT id,source_snapshot_json FROM fams_repair_request
                WHERE initial_batch_id=? AND initial_sheet_row=? AND asset_id=?
                AND repair_status='WAREHOUSE_PROCESSING' AND version=0 AND asset_version=0
                AND accepted_at IS NOT NULL AND processor_account_id=? FOR UPDATE
                """, (row, index) -> new Repair(row.getLong("id"), row.getString("source_snapshot_json")),
                opening.batch().toString(), opening.row(), opening.asset(), opening.actorId());
    }

    FactoryRound lockFactoryLoss(Opening opening, Instant lastSeenAt) {
        return db.queryForObject("""
                SELECT r.id AS repair_id,f.id AS round_id FROM fams_repair_request r
                JOIN fams_repair_factory_round f ON f.repair_id=r.id AND f.asset_id=r.asset_id
                WHERE r.initial_batch_id=? AND r.initial_sheet_row=? AND r.asset_id=?
                  AND r.version=0 AND f.initial_source AND f.version=0 AND f.dispatched_at<=?
                FOR UPDATE
                """, (row, index) -> new FactoryRound(row.getLong("repair_id"), row.getLong("round_id")),
                opening.batch().toString(), opening.row(), opening.asset(), lastSeenAt);
    }

    FactoryDispositionSource lockFactoryDispositionSource(Opening opening, Instant occurredAt) {
        return db.queryForObject("""
                SELECT r.id,r.source_snapshot_json,f.id AS round_id
                FROM fams_repair_request r JOIN fams_repair_factory_round f ON f.repair_id=r.id AND f.asset_id=r.asset_id
                WHERE r.initial_batch_id=? AND r.initial_sheet_row=? AND r.asset_id=? AND r.processor_account_id=?
                  AND r.version=0 AND r.asset_version=0 AND r.repair_status='WAREHOUSE_PROCESSING'
                  AND f.initial_source AND f.round_status='DISPATCHED' AND f.version=0 AND f.dispatched_at<=?
                FOR UPDATE
                """, (row, index) -> new FactoryDispositionSource(row.getLong("id"), row.getLong("round_id"),
                row.getString("source_snapshot_json")),
                opening.batch().toString(), opening.row(), opening.asset(), opening.actorId(), occurredAt);
    }

    List<RollbackRequest> lockRollbackRequests(long assetId, UUID batchId) {
        return db.query("""
                SELECT id,source_type,source_business_id,creator_account_id,request_status,version
                FROM fams_scrap_request WHERE asset_id=? AND initial_batch_id=? FOR UPDATE
                """, (row, index) -> new RollbackRequest(row.getLong("id"), row.getString("source_type"),
                row.getObject("source_business_id", Long.class), row.getLong("creator_account_id"),
                row.getString("request_status"), row.getLong("version")), assetId, batchId.toString());
    }

    long insertOpening(OpeningWrite write) {
        var opening = write.opening();
        db.update("""
                INSERT INTO fams_scrap_request(asset_id,creator_account_id,source_type,source_business_id,source_item_id,
                    source_snapshot_json,reason,observed_condition,proposed_disposition,asset_version,
                    initial_batch_id,initial_sheet_row,created_at,updated_at,processor_account_id,ownership_version)
                VALUES (?,?,?,?,?,?,?,?,?,0,?,?,?,?,?,?)
                """, opening.asset(), opening.actorId(), write.sourceType(), write.sourceBusinessId(),
                write.sourceItemId(), write.sourceSnapshotJson(), opening.reason(), opening.observedCondition(),
                opening.proposedDisposition(), opening.batch().toString(), opening.row(), opening.time(),
                opening.time(), write.processorAccountId(), write.processorAccountId() == null ? 0 : 1);
        return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
    }
}
