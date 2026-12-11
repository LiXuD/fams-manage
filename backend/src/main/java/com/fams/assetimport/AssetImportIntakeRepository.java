package com.fams.assetimport;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Reads upload, preview and authorization state at the import workflow's transaction boundaries. */
@Repository
@Profile("fams-product")
class AssetImportIntakeRepository {
    record UploadReplay(String id, String batchStatus, long previewVersion, String sourceSha256,
            String mappingJson, String importMode) {}
    record BatchTicket(String batchStatus, long previewVersion, String mappingJson, String importMode) {}
    record PreviewSource(byte[] sourceXlsx, String batchStatus, long previewVersion, String importMode) {}
    record ReportSource(String batchStatus, byte[] sourceXlsx) {}
    record OwnedReview(String reviewStatus, long previewVersion, long processorAccountId, Long decidedBy,
            String jobId) {}
    record ReviewRequestBatch(String batchStatus, long previewVersion, int readyRows) {}
    record ReviewDecisionBatch(String batchStatus, long previewVersion, String sourceSha256, int readyRows,
            int errorRows) {}
    record PendingReview(String reviewStatus, long previewVersion) {}
    record DecisionReview(String reviewStatus, long previewVersion, long processorAccountId,
            String windowStatus, LocalDateTime expiresAt) {}
    record OpenWindow(long id, long assignedOperatorId, LocalDateTime expiresAt) {}
    record WindowExpiry(long id, LocalDateTime expiresAt) {}
    record WindowState(long assignedOperatorId, LocalDateTime expiresAt, String windowStatus) {}

    private static final DataClassRowMapper<UploadReplay> UPLOAD_REPLAY =
            new DataClassRowMapper<>(UploadReplay.class);
    private static final DataClassRowMapper<BatchTicket> BATCH_TICKET =
            new DataClassRowMapper<>(BatchTicket.class);
    private static final DataClassRowMapper<PreviewSource> PREVIEW_SOURCE =
            new DataClassRowMapper<>(PreviewSource.class);
    private static final DataClassRowMapper<ReportSource> REPORT_SOURCE =
            new DataClassRowMapper<>(ReportSource.class);
    private static final DataClassRowMapper<OwnedReview> OWNED_REVIEW =
            new DataClassRowMapper<>(OwnedReview.class);
    private static final DataClassRowMapper<ReviewRequestBatch> REVIEW_REQUEST_BATCH =
            new DataClassRowMapper<>(ReviewRequestBatch.class);
    private static final DataClassRowMapper<ReviewDecisionBatch> REVIEW_DECISION_BATCH =
            new DataClassRowMapper<>(ReviewDecisionBatch.class);
    private static final DataClassRowMapper<PendingReview> PENDING_REVIEW =
            new DataClassRowMapper<>(PendingReview.class);
    private static final DataClassRowMapper<DecisionReview> DECISION_REVIEW =
            new DataClassRowMapper<>(DecisionReview.class);
    private static final DataClassRowMapper<OpenWindow> OPEN_WINDOW =
            new DataClassRowMapper<>(OpenWindow.class);
    private static final DataClassRowMapper<WindowExpiry> WINDOW_EXPIRY =
            new DataClassRowMapper<>(WindowExpiry.class);
    private static final DataClassRowMapper<WindowState> WINDOW_STATE =
            new DataClassRowMapper<>(WindowState.class);

    private final JdbcTemplate db;

    AssetImportIntakeRepository(JdbcTemplate db) {
        this.db = db;
    }

    boolean lockUploadActor(long actorId) {
        return !db.queryForList("""
                SELECT id FROM fams_system_account WHERE id=? FOR UPDATE
                """, Long.class, actorId).isEmpty();
    }

    UploadReplay lockUpload(long actorId, String uploadKey) {
        return db.query("""
                SELECT id,batch_status,preview_version,source_sha256,mapping_json,import_mode
                FROM fams_asset_import_batch WHERE actor_account_id=? AND upload_key=? FOR UPDATE
                """, UPLOAD_REPLAY, actorId, uploadKey).stream().findFirst().orElse(null);
    }

    BatchTicket findTicket(long actorId, UUID batchId) {
        return db.query("""
                SELECT batch_status,preview_version,mapping_json,import_mode
                FROM fams_asset_import_batch WHERE id=? AND actor_account_id=?
                """, BATCH_TICKET, batchId.toString(), actorId).stream().findFirst().orElse(null);
    }

    byte[] findWorkbook(long actorId, UUID batchId) {
        return db.queryForList("""
                SELECT source_xlsx FROM fams_asset_import_batch WHERE id=? AND actor_account_id=?
                """, byte[].class, batchId.toString(), actorId).stream().findFirst().orElse(null);
    }

    PreviewSource lockPreview(long actorId, UUID batchId) {
        return db.query("""
                SELECT source_xlsx,batch_status,preview_version,import_mode
                FROM fams_asset_import_batch WHERE id=? AND actor_account_id=? FOR UPDATE
                """, PREVIEW_SOURCE, batchId.toString(), actorId).stream().findFirst().orElse(null);
    }

    String findReviewStatus(UUID batchId) {
        return db.queryForList("""
                SELECT review_status FROM fams_asset_import_review WHERE batch_id=?
                """, String.class, batchId.toString()).stream().findFirst().orElse(null);
    }

    String currentCalendarSnapshot() {
        return db.queryForList("""
                SELECT parameter.snapshot_json FROM fams_business_parameter_state state
                JOIN fams_business_parameter_version parameter ON parameter.id=state.current_version_id
                WHERE state.singleton_id=1
                """, String.class).stream().findFirst().orElse("{}");
    }

    void reconcileInitialIssues(UUID batchId, Timestamp observed, String calendar, Timestamp dueAt) {
        db.update("""
                UPDATE fams_initial_import_issue issue
                LEFT JOIN fams_asset_import_row row_result ON row_result.batch_id=issue.batch_id
                    AND row_result.sheet_row=issue.sheet_row AND row_result.row_status='ERROR'
                SET issue.resolved_at=GREATEST(?,issue.first_seen_at)
                WHERE issue.batch_id=? AND issue.active_guard=1 AND row_result.batch_id IS NULL
                """, observed, batchId.toString());
        db.update("""
                INSERT INTO fams_initial_import_issue (batch_id,sheet_row,first_seen_at,calendar_snapshot_json,due_at)
                SELECT row_result.batch_id,row_result.sheet_row,?,?,?
                FROM fams_asset_import_row row_result
                LEFT JOIN fams_initial_import_issue issue ON issue.batch_id=row_result.batch_id
                    AND issue.sheet_row=row_result.sheet_row AND issue.active_guard=1
                WHERE row_result.batch_id=? AND row_result.row_status='ERROR' AND issue.id IS NULL
                """, observed, calendar, dueAt, batchId.toString());
    }

    ReportSource findReportSource(long actorId, UUID batchId) {
        return db.query("""
                SELECT batch_status,source_xlsx FROM fams_asset_import_batch WHERE id=? AND actor_account_id=?
                """, REPORT_SOURCE, batchId.toString(), actorId).stream().findFirst().orElse(null);
    }

    OwnedReview findOwnedReview(long operatorId, UUID batchId) {
        return db.query("""
                SELECT r.review_status,r.preview_version,r.processor_account_id,r.decided_by,b.job_id
                FROM fams_asset_import_review r JOIN fams_asset_import_batch b ON b.id=r.batch_id
                WHERE r.batch_id=? AND b.actor_account_id=?
                """, OWNED_REVIEW, batchId.toString(), operatorId).stream().findFirst().orElse(null);
    }

    ReviewRequestBatch lockReviewRequestBatch(long operatorId, UUID batchId) {
        return db.query("""
                SELECT batch_status,preview_version,ready_rows
                FROM fams_asset_import_batch WHERE id=? AND actor_account_id=? AND import_mode='INITIAL' FOR UPDATE
                """, REVIEW_REQUEST_BATCH, batchId.toString(), operatorId).stream().findFirst().orElse(null);
    }

    WindowExpiry lockAssignedWindow(long operatorId) {
        return db.query("""
                SELECT id,expires_at FROM fams_initialization_window
                WHERE window_status='OPEN' AND assigned_operator_id=? FOR UPDATE
                """, WINDOW_EXPIRY, operatorId).stream().findFirst().orElse(null);
    }

    PendingReview lockReviewState(UUID batchId) {
        return db.query("""
                SELECT review_status,preview_version FROM fams_asset_import_review WHERE batch_id=? FOR UPDATE
                """, PENDING_REVIEW, batchId.toString()).stream().findFirst().orElse(null);
    }

    ReviewDecisionBatch lockReviewDecisionBatch(UUID batchId) {
        return db.query("""
                SELECT batch_status,preview_version,source_sha256,ready_rows,error_rows
                FROM fams_asset_import_batch WHERE id=? FOR UPDATE
                """, REVIEW_DECISION_BATCH, batchId.toString()).stream().findFirst().orElse(null);
    }

    DecisionReview lockReviewWithWindow(UUID batchId) {
        return db.query("""
                SELECT r.review_status,r.preview_version,r.processor_account_id,w.window_status,w.expires_at
                FROM fams_asset_import_review r JOIN fams_initialization_window w ON w.id=r.window_id
                WHERE r.batch_id=? FOR UPDATE
                """, DECISION_REVIEW, batchId.toString()).stream().findFirst().orElse(null);
    }

    OpenWindow findOpenWindow() {
        return db.query("""
                SELECT id,assigned_operator_id,expires_at FROM fams_initialization_window WHERE window_status='OPEN'
                """, OPEN_WINDOW).stream().findFirst().orElse(null);
    }

    WindowExpiry lockOpenWindow() {
        return db.query("""
                SELECT id,expires_at FROM fams_initialization_window WHERE window_status='OPEN' FOR UPDATE
                """, WINDOW_EXPIRY).stream().findFirst().orElse(null);
    }

    WindowState lockWindow(long windowId) {
        return db.query("""
                SELECT assigned_operator_id,expires_at,window_status FROM fams_initialization_window WHERE id=? FOR UPDATE
                """, WINDOW_STATE, windowId).stream().findFirst().orElse(null);
    }
}
