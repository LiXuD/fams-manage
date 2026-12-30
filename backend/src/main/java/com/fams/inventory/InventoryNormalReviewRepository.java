package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Objects;

@Repository
@Profile("fams-product")
class InventoryNormalReviewRepository {
    private static final String OBSERVATION_COLUMNS = """
            SELECT o.id,o.task_id,o.client_event_id,o.actor_account_id,o.binding_id,o.device_id,o.item_id,
                   o.assignment_version,o.recheck_generation,o.snapshot_asset_version,o.source,o.asset_code,
                   o.raw_observed_at,o.first_persisted_at,o.client_expires_at,o.calibrated_observed_at,
                   o.calibrated_persisted_at,o.calibration_id,o.received_at,o.facts_json,
                   o.payload_sha256,o.fact_sha256,o.outcome,o.receipt_json
            """;
    private static final String OBSERVATION_FROM = " FROM fams_inventory_observation o";
    private static final DataClassRowMapper<Observation> OBSERVATION =
            new DataClassRowMapper<>(Observation.class);
    private static final DataClassRowMapper<ReviewWinner> WINNER = new DataClassRowMapper<>(ReviewWinner.class);
    private final JdbcTemplate db;

    InventoryNormalReviewRepository(JdbcTemplate db) {
        this.db = db;
    }

    record Observation(long id, long taskId, String clientEventId, long actorAccountId, Long bindingId,
            String deviceId, Long itemId, long assignmentVersion, long recheckGeneration, Long snapshotAssetVersion,
            String source, String assetCode, LocalDateTime rawObservedAt, LocalDateTime firstPersistedAt,
            LocalDateTime clientExpiresAt, LocalDateTime calibratedObservedAt, LocalDateTime calibratedPersistedAt,
            String calibrationId, LocalDateTime receivedAt, String factsJson, String payloadSha256,
            String factSha256, String outcome, String receiptJson) {}

    record ReviewWinner(long reviewerAccountId, String reviewerUsername, LocalDateTime reviewedAt,
            String reviewStatus, long version) {}

    boolean hasConflictingEvidence(long taskId, long itemId, long generation) {
        // Lock every conflict in this round, including those beyond the first matching observation.
        Long conflicts = db.queryForObject("""
                SELECT COUNT(*) FROM fams_inventory_observation
                WHERE task_id=? AND item_id=? AND recheck_generation=?
                    AND outcome NOT IN ('ACCEPTED','DUPLICATE','EXPIRED','LATE_REVIEW') FOR SHARE
                """, Long.class, taskId, itemId, generation);
        return Objects.requireNonNull(conflicts) > 0;
    }

    Observation candidate(long itemId, long generation) {
        return db.query(OBSERVATION_COLUMNS + """
                FROM fams_inventory_round_result r JOIN fams_inventory_observation o ON o.id=r.observation_id
                WHERE r.item_id=? AND r.recheck_generation=? FOR SHARE
                """, OBSERVATION, itemId, generation).stream().findFirst().orElse(null);
    }

    InventoryTaskRepository.Rows<Observation> observations(long taskId, Long itemId, int size, long offset) {
        String scope = OBSERVATION_FROM + (itemId == null
                ? " WHERE o.task_id=? AND o.item_id IS NULL" : " WHERE o.task_id=? AND o.item_id=?");
        Object[] filters = itemId == null ? new Object[]{taskId} : new Object[]{taskId, itemId};
        long total = Objects.requireNonNull(
                db.queryForObject("SELECT COUNT(*)" + scope + " FOR SHARE", Long.class, filters));
        Object[] arguments = itemId == null
                ? new Object[]{taskId, size, offset} : new Object[]{taskId, itemId, size, offset};
        var rows = db.query(OBSERVATION_COLUMNS + scope + " ORDER BY o.id LIMIT ? OFFSET ? FOR SHARE",
                OBSERVATION, arguments);
        return new InventoryTaskRepository.Rows<>(rows, total);
    }

    Observation findingObservation(long taskId, long observationId, boolean recollectionTarget) {
        String outcomes = recollectionTarget ? "o.outcome='FINDING_REVIEW'"
                : "o.outcome IN ('FINDING_REVIEW','TIME_REVIEW')";
        return db.query(OBSERVATION_COLUMNS + OBSERVATION_FROM
                        + " WHERE o.task_id=? AND o.id=? AND o.item_id IS NULL AND " + outcomes + " FOR SHARE",
                OBSERVATION, taskId, observationId).stream().findFirst().orElse(null);
    }

    InventoryTaskRepository.Rows<Observation> recollectionTargets(
            long taskId, long observationId, LocalDateTime receivedAt, int size, long offset) {
        String scope = OBSERVATION_FROM + " " + """
                WHERE o.task_id=? AND o.item_id IS NULL AND o.id>? AND o.outcome='FINDING_REVIEW'
                    AND o.calibrated_observed_at IS NOT NULL AND o.calibrated_persisted_at IS NOT NULL
                    AND o.calibrated_observed_at>=?
                """;
        var rows = db.query(OBSERVATION_COLUMNS + scope + " ORDER BY o.id LIMIT ? OFFSET ? FOR SHARE",
                OBSERVATION, taskId, observationId, receivedAt, size, offset);
        long total = Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + scope,
                Long.class, taskId, observationId, receivedAt));
        return new InventoryTaskRepository.Rows<>(rows, total);
    }

    ReviewWinner reviewWinner(long taskId, long itemId, long generation) {
        return db.query("""
                SELECT reviewer_account_id,reviewer_username,reviewed_at,review_status,version
                FROM fams_inventory_item_review WHERE task_id=? AND item_id=? AND recheck_generation=? FOR SHARE
                """, WINNER, taskId, itemId, generation).stream().findFirst().orElse(null);
    }
}
