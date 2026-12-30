package com.fams.assetimport;

import com.fams.job.DurableJobService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Holds a batch for administrator review before submitting its durable publication task. */
@Service
@Profile("fams-product")
public class AssetImportReviewService {
    /**
     * Review state projection: status, the preview version under review, the requesting
     * processor, the deciding administrator and the queued publication job id once approved.
     */
    public record Review(UUID batchId, String status, long previewVersion,
                         String processorAccountId, String decidedBy, UUID jobId) { }
    /** One administrator work-queue entry: batch identity, row counters and requesting operator. */
    public record Pending(UUID batchId, long previewVersion, int readyRows, int errorRows,
                          String operatorUsername, java.time.Instant requestedAt) { }

    private final JdbcTemplate db;
    private final AssetImportEvents events;
    private final AssetImportIntakeRepository intake;
    private final DurableJobService jobs;
    private final ObjectMapper json;
    private final Clock clock;

    /**
     * Wires the service to its persistence, job, JSON and clock collaborators.
     *
     * @param db JDBC template for the batch, review, window and event tables
     * @param intake fixed upload, preview and workflow reads
     * @param jobs durable job service receiving the publication task on approval
     * @param json mapper used to project stored row JSON and event details
     * @param clock timestamp source for window expiry checks
     */
    public AssetImportReviewService(JdbcTemplate db, AssetImportIntakeRepository intake,
            DurableJobService jobs, ObjectMapper json, Clock clock) {
        this.db = db;
        this.intake = intake;
        this.jobs = jobs;
        this.json = json;
        this.clock = clock;
        this.events = new AssetImportEvents(db, json, clock);
    }

    /**
     * Loads the review state of a batch owned by the calling operator.
     *
     * @param operatorId owning operator account id
     * @param batchId batch whose review is loaded
     * @return current review projection
     * @throws IllegalStateException with code {@code ASSET_IMPORT_REVIEW_NOT_FOUND} when the
     *         review does not exist or the batch belongs to another operator
     */
    @Transactional(readOnly = true)
    public Review getOwned(long operatorId, UUID batchId) {
        var row = intake.findOwnedReview(operatorId, batchId);
        if (row == null) { throw new IllegalStateException("ASSET_IMPORT_REVIEW_NOT_FOUND"); }
        return new Review(batchId, row.reviewStatus(), row.previewVersion(),
                Long.toString(row.processorAccountId()), row.decidedBy() == null ? null : row.decidedBy().toString(),
                row.jobId() == null ? null : UUID.fromString(row.jobId()));
    }

    /**
     * Pages the administrator work queue of PENDING reviews, ordered by request time then batch
     * id, 50 entries per page.
     *
     * @param page 1-based page number, at most 1,000,000
     * @return the pending entries of the requested page
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for an
     *         out-of-range page number
     */
    @Transactional(readOnly = true)
    public List<Pending> pending(int page) {
        if (page < 1 || page > 1_000_000) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        return db.query("SELECT r.batch_id,r.preview_version,r.requested_at,b.ready_rows,"
                + "b.error_rows,a.username FROM fams_asset_import_review r "
                + "JOIN fams_asset_import_batch b ON b.id=r.batch_id "
                + "JOIN fams_system_account a ON a.id=r.processor_account_id "
                + "WHERE r.review_status='PENDING' ORDER BY r.requested_at,r.batch_id LIMIT 50 OFFSET ?",
                (result, index) -> new Pending(UUID.fromString(result.getString("batch_id")),
                        result.getLong("preview_version"), result.getInt("ready_rows"),
                        result.getInt("error_rows"), result.getString("username"),
                        result.getTimestamp("requested_at").toInstant()), (page - 1) * 50);
    }

    /**
     * Pages the persisted preview rows of a batch for the reviewing administrator, filtered to
     * READY or ERROR rows, 50 entries per page ordered by sheet row. Only batches with a PENDING
     * review are readable through this entrance.
     *
     * @param batchId batch under review
     * @param status row-status filter, either READY or ERROR
     * @param page 1-based page number, at most 1,000,000
     * @return page of preview rows plus the total count under the same filter
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for bad
     *         arguments or an unknown status filter
     * @throws IllegalStateException with code {@code ASSET_IMPORT_REVIEW_NOT_FOUND} when the
     *         batch has no pending review
     */
    @Transactional(readOnly = true)
    public AssetImportBatchService.RowPage rowsForAdmin(UUID batchId, String status, int page) {
        if (batchId == null || status == null || page < 1 || page > 1_000_000
                || !Set.of("READY", "ERROR").contains(status)) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        Integer pending = db.queryForObject("SELECT COUNT(*) FROM fams_asset_import_review "
                + "WHERE batch_id=? AND review_status='PENDING'", Integer.class, batchId.toString());
        if (pending == null || pending == 0) {
            throw new IllegalStateException("ASSET_IMPORT_REVIEW_NOT_FOUND");
        }
        int total = java.util.Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_asset_import_row WHERE batch_id=? AND row_status=?",
                Integer.class, batchId.toString(), status));
        var items = db.query("SELECT sheet_row,row_status,source_json,resolved_json,errors_json "
                + "FROM fams_asset_import_row WHERE batch_id=? AND row_status=? "
                + "ORDER BY sheet_row LIMIT 50 OFFSET ?", (result, index) ->
                        new AssetImportBatchService.PreviewRow(result.getInt("sheet_row"),
                                result.getString("row_status"), json.readTree(result.getString("source_json")),
                                result.getString("resolved_json") == null ? null
                                        : json.readTree(result.getString("resolved_json")),
                                result.getString("errors_json") == null ? null
                                        : json.readTree(result.getString("errors_json"))),
                batchId.toString(), status, (page - 1) * 50);
        return new AssetImportBatchService.RowPage(total, items);
    }

    /**
     * Submits a previewed batch for administrator review under the operator's currently open
     * initialization window. A PENDING review at the same preview version is an idempotent
     * replay; only a REJECTED review may be requested again.
     *
     * @param operatorId requesting operator account id, must own the batch and the open window
     * @param batchId batch to submit
     * @param expectedVersion preview version being submitted, must match the stored version
     * @return review projection with status PENDING
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for a bad
     *         operator id, null batch id or expected version below 1
     * @throws IllegalStateException with code {@code ASSET_IMPORT_NOT_FOUND} when unowned,
     *         {@code ASSET_IMPORT_NOT_READY} when the batch is not PREVIEWED or has no ready
     *         rows, {@code ASSET_IMPORT_VERSION_CONFLICT} on a stale version,
     *         {@code ASSET_IMPORT_WINDOW_CLOSED} without an open unexpired window assigned to
     *         the operator, or {@code ASSET_IMPORT_REVIEW_LOCKED} when a non-rejected review
     *         already exists
     */
    @Transactional
    public Review request(long operatorId, UUID batchId, long expectedVersion) {
        if (operatorId < 1 || batchId == null || expectedVersion < 1) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        var batch = intake.lockReviewRequestBatch(operatorId, batchId);
        if (batch == null) { throw new IllegalStateException("ASSET_IMPORT_NOT_FOUND"); }
        if (!"PREVIEWED".equals(batch.batchStatus()) || batch.readyRows() == 0) {
            throw new IllegalStateException("ASSET_IMPORT_NOT_READY");
        }
        if (batch.previewVersion() != expectedVersion) {
            throw new IllegalStateException("ASSET_IMPORT_VERSION_CONFLICT");
        }
        var window = intake.lockAssignedWindow(operatorId);
        if (window == null || !window.expiresAt().toInstant(ZoneOffset.UTC).isAfter(clock.instant())) {
            throw new IllegalStateException("ASSET_IMPORT_WINDOW_CLOSED");
        }
        long windowId = window.id();
        var previous = intake.lockReviewState(batchId);
        if (previous != null) {
            if ("PENDING".equals(previous.reviewStatus()) && previous.previewVersion() == expectedVersion) {
                return new Review(batchId, "PENDING", expectedVersion,
                        Long.toString(operatorId), null, null);
            }
            if (!"REJECTED".equals(previous.reviewStatus())) {
                throw new IllegalStateException("ASSET_IMPORT_REVIEW_LOCKED");
            }
            db.update("UPDATE fams_asset_import_review SET window_id=?,processor_account_id=?,"
                    + "preview_version=?,review_status='PENDING',requested_at=?,decided_by=NULL,"
                    + "decided_at=NULL,decision_reason=NULL WHERE batch_id=?", windowId, operatorId,
                    expectedVersion, Timestamp.from(clock.instant()), batchId.toString());
        } else {
            db.update("INSERT INTO fams_asset_import_review (batch_id,window_id,processor_account_id,"
                    + "preview_version,review_status,requested_at) VALUES (?,?,?,?,'PENDING',?)",
                    batchId.toString(), windowId, operatorId, expectedVersion,
                    Timestamp.from(clock.instant()));
        }
        events.append(batchId, operatorId, "ASSET_IMPORT_REVIEW_REQUESTED",
                Map.of("version", expectedVersion, "windowId", windowId));
        return new Review(batchId, "PENDING", expectedVersion, Long.toString(operatorId), null, null);
    }

    /**
     * Records the administrator decision on a PENDING review. The decision reason is mandatory;
     * the deciding administrator must differ from the requesting processor and the review must
     * still target the current preview version. Approval additionally requires the operator's
     * initialization window to be open and unexpired, an explicit sampling confirmation and
     * both row counters to match the stored values; it submits the durable publication job
     * fenced by the source digest and moves the batch to QUEUED.
     *
     * @param administratorId deciding asset-admin account id
     * @param batchId batch under review
     * @param approve true to approve and queue publication, false to reject
     * @param reason mandatory decision reason, at most 500 characters after trimming
     * @param confirmedReadyRows ready-row count the administrator confirmed, required to approve
     * @param confirmedErrorRows error-row count the administrator confirmed, required to approve
     * @param sampleVerified explicit confirmation that sample rows were verified, required to
     *        approve
     * @return review projection with the recorded decision and, on approval, the job id
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_DECISION_INVALID} for a
     *         missing or oversized reason, or when approval confirmations are absent or the
     *         counters disagree with the stored values
     * @throws IllegalStateException with code {@code ASSET_IMPORT_NOT_FOUND} when the batch does
     *         not exist, {@code ASSET_IMPORT_REVIEW_LOCKED} when no PENDING review exists, the
     *         batch left PREVIEWED, the administrator is the processor or the version moved on,
     *         or {@code ASSET_IMPORT_WINDOW_CLOSED} when approving outside an open unexpired
     *         window
     */
    @Transactional
    public Review decide(long administratorId, UUID batchId, boolean approve, String reason,
            Integer confirmedReadyRows, Integer confirmedErrorRows, boolean sampleVerified) {
        validateDecisionInput(administratorId, batchId, reason);
        var batch = intake.lockReviewDecisionBatch(batchId);
        if (batch == null) { throw new IllegalStateException("ASSET_IMPORT_NOT_FOUND"); }
        var review = requirePendingReview(batchId, batch, administratorId);
        long processorId = review.processorAccountId();
        long version = review.previewVersion();
        if (approve && (!"OPEN".equals(review.windowStatus())
                || !review.expiresAt().toInstant(ZoneOffset.UTC).isAfter(clock.instant()))) {
            throw new IllegalStateException("ASSET_IMPORT_WINDOW_CLOSED");
        }
        verifyConfirmedCounts(approve, sampleVerified, confirmedReadyRows, confirmedErrorRows, batch);
        UUID jobId = null;
        if (approve) {
            var job = jobs.submit("ASSET_IMPORT", batchId.toString(), processorId,
                    batchId.toString(), batch.sourceSha256());
            jobId = job.id();
            db.update("UPDATE fams_asset_import_batch SET batch_status='QUEUED',job_id=?,updated_at=? "
                    + "WHERE id=?", jobId.toString(), Timestamp.from(clock.instant()), batchId.toString());
        }
        db.update("UPDATE fams_asset_import_review SET review_status=?,decided_by=?,decided_at=?,"
                + "decision_reason=? WHERE batch_id=?", approve ? "APPROVED" : "REJECTED",
                administratorId, Timestamp.from(clock.instant()), reason.strip(), batchId.toString());
        events.append(batchId, administratorId, "ASSET_IMPORT_REVIEW_DECIDED",
                Map.of("approved", approve, "version", version, "reason", reason.strip()));
        return new Review(batchId, approve ? "APPROVED" : "REJECTED", version,
                Long.toString(processorId), Long.toString(administratorId), jobId);
    }

    private static void validateDecisionInput(long administratorId, UUID batchId, String reason) {
        if (administratorId < 1 || batchId == null || reason == null || reason.isBlank()
                || reason.strip().length() > 500) {
            throw new IllegalArgumentException("ASSET_IMPORT_DECISION_INVALID");
        }
    }

    private AssetImportIntakeRepository.DecisionReview requirePendingReview(UUID batchId,
            AssetImportIntakeRepository.ReviewDecisionBatch batch, long administratorId) {
        var review = intake.lockReviewWithWindow(batchId);
        if (review == null || !"PENDING".equals(review.reviewStatus()) || !"PREVIEWED".equals(batch.batchStatus())) {
            throw new IllegalStateException("ASSET_IMPORT_REVIEW_LOCKED");
        }
        long processorId = review.processorAccountId();
        long version = review.previewVersion();
        if (processorId == administratorId || version != batch.previewVersion()) {
            throw new IllegalStateException("ASSET_IMPORT_REVIEW_LOCKED");
        }
        return review;
    }

    private static void verifyConfirmedCounts(boolean approve, boolean sampleVerified,
            Integer confirmedReadyRows, Integer confirmedErrorRows,
            AssetImportIntakeRepository.ReviewDecisionBatch batch) {
        if (approve && (!sampleVerified || confirmedReadyRows == null || confirmedErrorRows == null
                || confirmedReadyRows != batch.readyRows() || confirmedErrorRows != batch.errorRows())) {
            throw new IllegalArgumentException("ASSET_IMPORT_DECISION_INVALID");
        }
    }
}
