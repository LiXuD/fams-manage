package com.fams.assetimport;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Fixed batch, authorization and asset projections for publication and rollback. */
@Repository
@Profile("fams-product")
class AssetImportExecutionRepository {
    record PublicationBatch(String batchStatus, String jobId, byte[] sourceXlsx, String mappingJson,
            int readyRows, long actorAccountId, AssetImportMode importMode) {}
    record DailyBatch(String batchStatus, long previewVersion, int readyRows, String sourceSha256, String jobId) {}
    record PublicationReview(String reviewStatus, long processorAccountId, Long decidedBy,
            String windowStatus, LocalDateTime expiresAt) {}
    record PublishedBatch(String batchStatus, String sourceSha256) {}
    record RollbackState(String rollbackStatus, long version, String jobId) {}
    record LockedRollback(String rollbackStatus, long version, long processorAccountId, Long decidedBy,
            String requestReason, String jobId) {}
    record PublishedAsset(long id, long version, String cardStage, String sourceText,
            AssetImportMode importMode) {}

    private static final DataClassRowMapper<PublicationBatch> PUBLICATION_BATCH =
            new DataClassRowMapper<>(PublicationBatch.class);
    private static final DataClassRowMapper<DailyBatch> DAILY_BATCH = new DataClassRowMapper<>(DailyBatch.class);
    private static final DataClassRowMapper<PublicationReview> PUBLICATION_REVIEW =
            new DataClassRowMapper<>(PublicationReview.class);
    private static final DataClassRowMapper<PublishedBatch> PUBLISHED_BATCH =
            new DataClassRowMapper<>(PublishedBatch.class);
    private static final DataClassRowMapper<RollbackState> ROLLBACK_STATE =
            new DataClassRowMapper<>(RollbackState.class);
    private static final DataClassRowMapper<LockedRollback> LOCKED_ROLLBACK =
            new DataClassRowMapper<>(LockedRollback.class);
    private static final DataClassRowMapper<PublishedAsset> PUBLISHED_ASSET =
            new DataClassRowMapper<>(PublishedAsset.class);

    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;

    AssetImportExecutionRepository(JdbcTemplate db) {
        this.db = db;
        this.named = new NamedParameterJdbcTemplate(db);
    }

    boolean hasDownstreamEvent(List<Long> assetIds, String originEvent) {
        // 阿里规约 04：列表和事件类型均由 JDBC 绑定。
        return !named.queryForList("""
                SELECT 1 FROM fams_asset_timeline_event
                WHERE asset_id IN (:ids) AND event_type<>:origin LIMIT 1
                """, Map.of("ids", assetIds, "origin", originEvent), Integer.class).isEmpty();
    }

    /** Opening locks belong to this batch. Only other active business locks block rollback. */
    boolean hasExternalLock(List<Long> assetIds, UUID batchId) {
        return !named.queryForList("""
                SELECT 1 FROM fams_asset_business_lock l
                WHERE l.asset_id IN (:ids) AND l.released_at IS NULL
                    AND NOT EXISTS (SELECT 1 FROM fams_scrap_request r WHERE r.id=l.business_id
                        AND l.business_type='SCRAP' AND r.initial_batch_id=:batch)
                    AND NOT EXISTS (SELECT 1 FROM fams_repair_request r WHERE r.id=l.business_id
                        AND l.business_type='REPAIR' AND r.initial_batch_id=:batch)
                LIMIT 1
                """, Map.of("ids", assetIds, "batch", batchId.toString()), Integer.class).isEmpty();
    }

    PublicationBatch lockPublicationBatch(UUID batchId) {
        return db.query("""
                SELECT batch_status,job_id,source_xlsx,mapping_json,ready_rows,actor_account_id,import_mode
                FROM fams_asset_import_batch WHERE id=? FOR UPDATE
                """, PUBLICATION_BATCH, batchId.toString()).stream().findFirst().orElse(null);
    }

    DailyBatch lockOwnedDailyBatch(long operatorId, UUID batchId) {
        return db.query("""
                SELECT batch_status,preview_version,ready_rows,source_sha256,job_id
                FROM fams_asset_import_batch WHERE id=? AND actor_account_id=? AND import_mode='DAILY'
                FOR UPDATE
                """, DAILY_BATCH, batchId.toString(), operatorId).stream().findFirst().orElse(null);
    }

    List<String> dailyReadyRows(UUID batchId) {
        return db.queryForList("""
                SELECT resolved_json FROM fams_asset_import_row
                WHERE batch_id=? AND row_status='READY' ORDER BY sheet_row
                """, String.class, batchId.toString());
    }

    PublicationReview lockPublicationReview(UUID batchId) {
        return db.query("""
                SELECT r.review_status,r.processor_account_id,r.decided_by,w.window_status,w.expires_at
                FROM fams_asset_import_review r JOIN fams_initialization_window w ON w.id=r.window_id
                WHERE r.batch_id=? FOR UPDATE
                """, PUBLICATION_REVIEW, batchId.toString()).stream().findFirst().orElse(null);
    }

    boolean lockEnabledRole(long accountId, String role) {
        return db.queryForList("""
                SELECT a.id FROM fams_system_account a JOIN fams_account_role r ON r.account_id=a.id
                WHERE a.id=? AND a.status='ENABLED' AND r.role_code=? FOR UPDATE
                """, Long.class, accountId, role).size() == 1;
    }

    PublishedBatch lockPublishedBatch(UUID batchId) {
        return db.query("""
                SELECT batch_status,source_sha256 FROM fams_asset_import_batch WHERE id=? FOR UPDATE
                """, PUBLISHED_BATCH, batchId.toString()).stream().findFirst().orElse(null);
    }

    String lockOwnedBatchStatus(long operatorId, UUID batchId) {
        return db.queryForList("""
                SELECT batch_status FROM fams_asset_import_batch WHERE id=? AND actor_account_id=? FOR UPDATE
                """, String.class, batchId.toString(), operatorId).stream().findFirst().orElse(null);
    }

    RollbackState findOwnedRollback(long operatorId, UUID batchId) {
        return db.query("""
                SELECT r.rollback_status,r.version,r.job_id
                FROM fams_asset_import_rollback r JOIN fams_asset_import_batch b ON b.id=r.batch_id
                WHERE r.batch_id=? AND b.actor_account_id=?
                """, ROLLBACK_STATE, batchId.toString(), operatorId).stream().findFirst().orElse(null);
    }

    LockedRollback lockRollback(UUID batchId) {
        return db.query("""
                SELECT rollback_status,version,processor_account_id,decided_by,request_reason,job_id
                FROM fams_asset_import_rollback WHERE batch_id=? FOR UPDATE
                """, LOCKED_ROLLBACK, batchId.toString()).stream().findFirst().orElse(null);
    }

    List<PublishedAsset> lockPublishedAssets(UUID batchId) {
        return db.query("""
                SELECT a.id,a.version,a.card_stage,a.source_text,b.import_mode
                FROM fams_asset_import_publication p JOIN fams_asset a ON a.id=p.asset_id
                JOIN fams_asset_import_batch b ON b.id=p.batch_id
                WHERE p.batch_id=? ORDER BY a.id FOR UPDATE
                """, PUBLISHED_ASSET, batchId.toString());
    }
}
