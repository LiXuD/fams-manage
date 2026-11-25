package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Fixed evidence projections with the same shared and exclusive locks as the review workflow. */
@Repository
@Profile("fams-product")
class InventorySelectionRepository {
    private static final String REVIEW_COLUMNS = """
            SELECT item_id, recheck_generation, task_id, observation_id, review_status, verified_observed_at,
                   reviewed_asset_version, reason, evidence, reviewer_account_id, reviewer_username, reviewed_at,
                   version
            FROM fams_inventory_item_review
            """;
    private static final String EVENT_COLUMNS = """
            SELECT item_id, recheck_generation, review_version, task_id, observation_id, review_status,
                   verified_observed_at, time_source, reviewed_asset_version, physical_snapshot_json,
                   movement_digest, movement_count, reason, evidence, actor_account_id, actor_username,
                   recorded_at
            FROM fams_inventory_selection_event
            """;
    private static final String SUBJECT_COLUMNS = """
            SELECT observation_id, dimension, task_id, item_id, recheck_generation, subject_status, method,
                   reason, evidence, reviewer_account_id, reviewer_username, reviewed_at, version
            FROM fams_inventory_review_subject
            """;
    private static final String DECISION_COLUMNS = """
            SELECT id, task_id, observation_id, dimension, before_version, after_version, method, subject_status,
                   reason, evidence, reviewed_asset_version, actor_account_id, actor_username, occurred_at
            FROM fams_inventory_review_decision
            """;
    private static final String TRANSFER_LINK_COLUMNS = """
            SELECT observation_id, dimension, decision_version, transfer_id, transfer_item_id, created_at
            FROM fams_inventory_review_transfer
            """;
    private static final String REPAIR_LINK_COLUMNS = """
            SELECT observation_id, dimension, decision_version, repair_id, created_at
            FROM fams_inventory_review_repair
            """;
    private static final String DISPOSITION_COLUMNS = """
            SELECT observation_id, task_id, item_id, recheck_generation, counter_observation_id,
                   counter_review_version, disposition, reviewed_asset_version, context_digest, reason, evidence,
                   actor_account_id, actor_username, recorded_at, version
            FROM fams_inventory_evidence_disposition
            """;
    private static final String OBSERVATION_COLUMNS = """
            SELECT id, item_id, recheck_generation, first_persisted_at, client_expires_at,
                   calibrated_observed_at, calibrated_persisted_at, calibration_id, received_at, facts_json,
                   outcome, receipt_json
            FROM fams_inventory_observation
            """;
    private static final DataClassRowMapper<Review> REVIEW = new DataClassRowMapper<>(Review.class);
    private static final DataClassRowMapper<Event> EVENT = new DataClassRowMapper<>(Event.class);
    private static final DataClassRowMapper<Subject> SUBJECT = new DataClassRowMapper<>(Subject.class);
    private static final DataClassRowMapper<Decision> DECISION = new DataClassRowMapper<>(Decision.class);
    private static final DataClassRowMapper<TransferLink> TRANSFER_LINK = new DataClassRowMapper<>(TransferLink.class);
    private static final DataClassRowMapper<RepairLink> REPAIR_LINK = new DataClassRowMapper<>(RepairLink.class);
    private static final DataClassRowMapper<Disposition> DISPOSITION = new DataClassRowMapper<>(Disposition.class);
    private static final DataClassRowMapper<Observation> OBSERVATION = new DataClassRowMapper<>(Observation.class);
    private static final DataClassRowMapper<Receipt> RECEIPT = new DataClassRowMapper<>(Receipt.class);
    private static final DataClassRowMapper<Calibration> CALIBRATION = new DataClassRowMapper<>(Calibration.class);
    private static final DataClassRowMapper<SubjectState> SUBJECT_STATE = new DataClassRowMapper<>(SubjectState.class);

    private final JdbcTemplate db;

    InventorySelectionRepository(JdbcTemplate db) {
        this.db = db;
    }

    Review review(long itemId, long generation) {
        return db.query(REVIEW_COLUMNS + " WHERE item_id=? AND recheck_generation=? FOR UPDATE",
                REVIEW, itemId, generation).stream().findFirst().orElse(null);
    }

    List<Event> events(long taskId, long itemId, int size, long offset) {
        return db.query(EVENT_COLUMNS + " WHERE task_id=? AND item_id=?"
                + " ORDER BY recheck_generation,review_version LIMIT ? OFFSET ? FOR SHARE",
                EVENT, taskId, itemId, size, offset);
    }

    Event event(long itemId, long generation, long version) {
        return db.query(EVENT_COLUMNS + " WHERE item_id=? AND recheck_generation=? AND review_version=? FOR SHARE",
                EVENT, itemId, generation, version).stream().findFirst().orElse(null);
    }

    long eventCount(long taskId, long itemId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_inventory_selection_event WHERE task_id=? AND item_id=? FOR SHARE",
                Long.class, taskId, itemId), "INVENTORY_SELECTION_TOTAL_REQUIRED");
    }

    Receipt receipt(long taskId, long actorId, String operation, UUID key) {
        return db.query("""
                SELECT payload_sha256,CAST(response_json AS CHAR) AS response_json FROM fams_inventory_review_receipt
                WHERE task_id=? AND actor_account_id=? AND operation=? AND request_id=? FOR UPDATE
                """, RECEIPT, taskId, actorId, operation, key.toString()).stream().findFirst().orElse(null);
    }

    Observation observation(long taskId, long itemId, long id, long generation) {
        return db.query(OBSERVATION_COLUMNS
                + " WHERE task_id=? AND item_id=? AND id=? AND recheck_generation=? FOR SHARE",
                OBSERVATION, taskId, itemId, id, generation)
                .stream().findFirst().orElseThrow(() -> new InventoryFailure(404, "INVENTORY_OBSERVATION_NOT_FOUND"));
    }

    List<Observation> observations(long taskId, long itemId, long generation) {
        return db.query(OBSERVATION_COLUMNS + " WHERE task_id=? AND item_id=? AND recheck_generation=?"
                + " ORDER BY id FOR SHARE", OBSERVATION, taskId, itemId, generation);
    }

    List<Subject> subjects(long observationId, boolean lock) {
        return db.query(SUBJECT_COLUMNS + " WHERE observation_id=? ORDER BY dimension"
                + (lock ? " FOR UPDATE" : " FOR SHARE"), SUBJECT, observationId);
    }

    List<SubjectState> subjectStates(long observationId) {
        return db.query("SELECT dimension,subject_status FROM fams_inventory_review_subject"
                + " WHERE observation_id=? FOR SHARE", SUBJECT_STATE, observationId);
    }

    List<Decision> decisions(long observationId, String dimension) {
        return db.query(DECISION_COLUMNS + " WHERE observation_id=? AND dimension=? ORDER BY after_version FOR SHARE",
                DECISION, observationId, dimension);
    }

    List<TransferLink> transferLinks(long observationId, String dimension) {
        return db.query(TRANSFER_LINK_COLUMNS + " WHERE observation_id=? AND dimension=?"
                + " ORDER BY decision_version FOR SHARE", TRANSFER_LINK, observationId, dimension);
    }

    List<RepairLink> repairLinks(long observationId, String dimension) {
        return db.query(REPAIR_LINK_COLUMNS + " WHERE observation_id=? AND dimension=?"
                + " ORDER BY decision_version FOR SHARE", REPAIR_LINK, observationId, dimension);
    }

    List<Disposition> dispositions(long taskId, long itemId, int size, long offset) {
        return db.query(DISPOSITION_COLUMNS + " WHERE task_id=? AND item_id=?"
                + " ORDER BY observation_id LIMIT ? OFFSET ? FOR SHARE", DISPOSITION, taskId, itemId, size, offset);
    }

    long dispositionCount(long taskId, long itemId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_inventory_evidence_disposition WHERE task_id=? AND item_id=? FOR SHARE",
                Long.class, taskId, itemId), "INVENTORY_SELECTION_TOTAL_REQUIRED");
    }

    Disposition lockedDisposition(long observationId) {
        return db.query(DISPOSITION_COLUMNS + " WHERE observation_id=? FOR UPDATE", DISPOSITION, observationId)
                .stream().findFirst().orElse(null);
    }

    boolean hasCounterDisposition(long observationId, Long counterObservationId, long reviewVersion) {
        return !db.queryForList("""
                SELECT observation_id FROM fams_inventory_evidence_disposition
                WHERE observation_id=? AND counter_observation_id=? AND counter_review_version=? FOR SHARE
                """, Long.class, observationId, counterObservationId, reviewVersion).isEmpty();
    }

    Calibration sharedCalibration(String id) {
        return db.query("""
                SELECT client_time,server_time FROM fams_inventory_clock_calibration WHERE id=? FOR SHARE
                """, CALIBRATION, id).stream().findFirst().orElse(null);
    }

    boolean roundHasDecisions(long taskId, long itemId, long generation) {
        Long count = db.queryForObject("""
                SELECT (SELECT COUNT(*) FROM fams_inventory_evidence_disposition
                        WHERE task_id=? AND item_id=? AND recheck_generation=?)
                     + (SELECT COUNT(*) FROM fams_inventory_review_decision d
                        JOIN fams_inventory_observation o ON o.id=d.observation_id
                        WHERE d.task_id=? AND o.item_id=? AND o.recheck_generation=? AND d.method='VERIFY_SELECTED')
                """, Long.class, taskId, itemId, generation, taskId, itemId, generation);
        return count != null && count > 0;
    }

    boolean hasLinks(long observationId) {
        Long count = db.queryForObject("""
                SELECT (SELECT COUNT(*) FROM fams_inventory_review_transfer WHERE observation_id=?)
                     + (SELECT COUNT(*) FROM fams_inventory_review_repair WHERE observation_id=?)
                """, Long.class, observationId, observationId);
        return count != null && count > 0;
    }

    boolean hasLinks(long observationId, String dimension) {
        Long count = db.queryForObject("""
                SELECT (SELECT COUNT(*) FROM fams_inventory_review_transfer WHERE observation_id=? AND dimension=?)
                     + (SELECT COUNT(*) FROM fams_inventory_review_repair WHERE observation_id=? AND dimension=?)
                """, Long.class, observationId, dimension, observationId, dimension);
        return count != null && count > 0;
    }

    record Receipt(String payloadSha256, String responseJson) {}

    record Calibration(LocalDateTime clientTime, LocalDateTime serverTime) {}

    record SubjectState(String dimension, String subjectStatus) {}

    record Review(
            long itemId, long recheckGeneration, long taskId, Long observationId, String reviewStatus,
            LocalDateTime verifiedObservedAt, long reviewedAssetVersion, String reason, String evidence,
            long reviewerAccountId, String reviewerUsername, LocalDateTime reviewedAt, long version) {}

    record Event(
            long itemId, long recheckGeneration, long reviewVersion, long taskId, long observationId,
            String reviewStatus, LocalDateTime verifiedObservedAt, String timeSource, long reviewedAssetVersion,
            String physicalSnapshotJson, String movementDigest, long movementCount, String reason, String evidence,
            long actorAccountId, String actorUsername, LocalDateTime recordedAt) {}

    record Subject(
            long observationId, String dimension, long taskId, Long itemId, long recheckGeneration,
            String subjectStatus, String method, String reason, String evidence, Long reviewerAccountId,
            String reviewerUsername, LocalDateTime reviewedAt, long version) {}

    record Decision(
            long id, long taskId, long observationId, String dimension, long beforeVersion, long afterVersion,
            String method, String subjectStatus, String reason, String evidence, long reviewedAssetVersion,
            long actorAccountId, String actorUsername, LocalDateTime occurredAt) {}

    record TransferLink(
            long observationId, String dimension, long decisionVersion, long transferId, long transferItemId,
            LocalDateTime createdAt) {}

    record RepairLink(
            long observationId, String dimension, long decisionVersion, long repairId, LocalDateTime createdAt) {}

    record Disposition(
            long observationId, long taskId, long itemId, long recheckGeneration, long counterObservationId,
            long counterReviewVersion, String disposition, long reviewedAssetVersion, String contextDigest,
            String reason, String evidence, long actorAccountId, String actorUsername, LocalDateTime recordedAt,
            long version) {}

    record Observation(
            long id, Long itemId, long recheckGeneration, LocalDateTime firstPersistedAt,
            LocalDateTime clientExpiresAt, LocalDateTime calibratedObservedAt, LocalDateTime calibratedPersistedAt,
            String calibrationId, LocalDateTime receivedAt, String factsJson, String outcome, String receiptJson) {}
}
