package com.fams.assetimport;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Both approval and rollback append to the batch history in the caller's transaction. */
final class AssetImportEvents {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;

    AssetImportEvents(JdbcTemplate db, ObjectMapper json, Clock clock) {
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    void append(UUID batchId, long actorId, String action, Map<String, Object> detail) {
        db.update("""
                INSERT INTO fams_asset_import_event (batch_id,actor_account_id,action,detail_json,occurred_at)
                VALUES (?,?,?,?,?)
                """, batchId.toString(), actorId, action, json.writeValueAsString(detail), Timestamp.from(clock.instant()));
    }
}
