package com.fams.asset;

import org.springframework.jdbc.core.JdbcTemplate;

/** Lock all open ownership rows, including inconsistent historical rows, before deciding availability. */
public final class AssetBusinessLocks {
    private AssetBusinessLocks() { }

    public static boolean lockOpen(JdbcTemplate db, long assetId) {
        return !db.queryForList("""
                SELECT id FROM fams_asset_business_lock WHERE asset_id=? AND released_at IS NULL FOR UPDATE
                """, Long.class, assetId).isEmpty();
    }
}
