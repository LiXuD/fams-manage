package com.fams.repair;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Repair request facts and business-lock versions needed by the factory transaction. */
@Repository
@Profile("fams-product")
class RepairFactoryHeaderRepository {
    record Header(long id, long assetId, long version, long assetVersion, long ownershipVersion,
            String repairStatus, Long processorAccountId, String allowedMethod, String approvalSnapshotJson,
            String timezoneId, LocalDateTime acceptedAt) {
        Header withAssetVersion(long nextVersion) {
            return new Header(id, assetId, version, nextVersion, ownershipVersion, repairStatus,
                    processorAccountId, allowedMethod, approvalSnapshotJson, timezoneId, acceptedAt);
        }
    }

    private final JdbcTemplate db;

    RepairFactoryHeaderRepository(JdbcTemplate db) {
        this.db = db;
    }

    Header lock(long id) {
        return db.query("""
                SELECT id,asset_id,version,asset_version,ownership_version,repair_status,processor_account_id,
                    allowed_method,approval_snapshot_json,timezone_id,accepted_at
                FROM fams_repair_request WHERE id=? FOR UPDATE
                """, (row, index) -> new Header(row.getLong("id"), row.getLong("asset_id"),
                row.getLong("version"), row.getLong("asset_version"), row.getLong("ownership_version"),
                row.getString("repair_status"), row.getObject("processor_account_id", Long.class),
                row.getString("allowed_method"), row.getString("approval_snapshot_json"),
                row.getString("timezone_id"), row.getObject("accepted_at", LocalDateTime.class)),
                id).stream().findFirst().orElse(null);
    }

    List<Long> lockVersions(long assetId, long repairId) {
        return db.queryForList("""
                SELECT lock_version FROM fams_asset_business_lock WHERE asset_id=?
                    AND business_type='REPAIR' AND business_id=? AND business_item_id=?
                    AND released_at IS NULL FOR UPDATE
                """, Long.class, assetId, repairId, repairId);
    }

    Long findLockVersion(long assetId, long repairId) {
        return db.queryForList("""
                SELECT lock_version FROM fams_asset_business_lock WHERE asset_id=?
                    AND business_type='REPAIR' AND business_id=? AND released_at IS NULL
                """, Long.class, assetId, repairId).stream().findFirst().orElse(null);
    }
}
