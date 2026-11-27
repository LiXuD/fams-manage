package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Loads sealed source rows in legacy snapshot column order and preserves the seal's locks. */
@Repository
@Profile("fams-product")
class InventorySealSourceRepository {
    private static final String TASK = """
            SELECT id, name, task_status, range_json, starts_at, due_at, timezone_id, parameter_version_id,
                   expected_count, captured_result_count, assignment_version, version, creator_account_id,
                   publisher_account_id, copied_from_task_id, created_at, updated_at, published_at,
                   started_at, ended_at, end_reason
            FROM fams_inventory_task WHERE id=? AND task_status NOT IN ('DRAFT','DELETED') FOR UPDATE
            """;
    private static final String ITEMS = """
            SELECT id, task_id, asset_id, asset_version, snapshot_json, executor_account_id, assignment_version,
                   result_count, recheck_generation
            FROM fams_inventory_item WHERE task_id=? ORDER BY asset_id FOR SHARE
            """;
    private static final String REVIEW = """
            SELECT item_id, recheck_generation, task_id, observation_id, review_status, verified_observed_at,
                   reviewed_asset_version, reason, evidence, reviewer_account_id, reviewer_username, reviewed_at, version
            FROM fams_inventory_item_review
            """;
    private static final String OBSERVATIONS = """
            SELECT id, task_id, client_event_id, actor_account_id, binding_id, device_id, item_id, assignment_version,
                   recheck_generation, snapshot_asset_version, source, asset_code, raw_observed_at, first_persisted_at,
                   client_expires_at, calibrated_observed_at, calibrated_persisted_at, calibration_id, received_at,
                   facts_json, payload_sha256, fact_sha256, outcome, receipt_json
            FROM fams_inventory_observation WHERE task_id=? ORDER BY id FOR SHARE
            """;
    private static final String HISTORY = """
            SELECT item_id, recheck_generation, review_version, task_id, observation_id, review_status,
                   verified_observed_at, time_source, reviewed_asset_version, physical_snapshot_json, movement_digest,
                   movement_count, reason, evidence, actor_account_id, actor_username, recorded_at
            FROM fams_inventory_selection_event WHERE item_id=? ORDER BY recheck_generation,review_version
            """;
    private static final String REASONS = """
            SELECT id, task_id, item_id, recheck_generation, reason_kind, reason, evidence, reviewed_asset_version,
                   actor_account_id, actor_username, recorded_at
            FROM fams_inventory_unobserved_reason WHERE item_id=? ORDER BY recheck_generation
            """;

    // Snapshot writers historically serialize SQL column order and retain explicit nulls.
    private static final ColumnMapRowMapper SNAPSHOT = new ColumnMapRowMapper();
    private static final RowMapper<Source<InventoryTaskRepository.Task>> TASK_SOURCE =
            source(InventoryTaskRepository.Task.class);
    private static final RowMapper<Source<InventoryTaskRepository.Item>> ITEM_SOURCE =
            source(InventoryTaskRepository.Item.class);
    private static final RowMapper<Source<InventorySelectionRepository.Review>> REVIEW_SOURCE =
            source(InventorySelectionRepository.Review.class);
    private static final RowMapper<Source<InventorySelectionRepository.Observation>> OBSERVATION_SOURCE =
            source(InventorySelectionRepository.Observation.class);
    private static final RowMapper<Source<InventoryReadinessRepository.Reason>> REASON_SOURCE =
            source(InventoryReadinessRepository.Reason.class);
    private static final DataClassRowMapper<InventorySelectionRepository.Receipt> RECEIPT =
            new DataClassRowMapper<>(InventorySelectionRepository.Receipt.class);
    private static final DataClassRowMapper<LineageEvent> EVENT = new DataClassRowMapper<>(LineageEvent.class);

    private static final DataClassRowMapper<InventorySelectionRepository.Event> SELECTION_EVENT =
            new DataClassRowMapper<>(InventorySelectionRepository.Event.class);
    private static final DataClassRowMapper<InventorySelectionRepository.Subject> SUBJECTS =
            new DataClassRowMapper<>(InventorySelectionRepository.Subject.class);
    private static final DataClassRowMapper<InventorySelectionRepository.Decision> DECISIONS =
            new DataClassRowMapper<>(InventorySelectionRepository.Decision.class);
    private static final DataClassRowMapper<InventorySelectionRepository.TransferLink> TRANSFERS =
            new DataClassRowMapper<>(InventorySelectionRepository.TransferLink.class);
    private static final DataClassRowMapper<InventorySelectionRepository.RepairLink> REPAIRS =
            new DataClassRowMapper<>(InventorySelectionRepository.RepairLink.class);
    private static final DataClassRowMapper<InventorySelectionRepository.Disposition> DISPOSITION =
            new DataClassRowMapper<>(InventorySelectionRepository.Disposition.class);
    private static final DataClassRowMapper<FindingLink> FINDING_LINKS =
            new DataClassRowMapper<>(FindingLink.class);
    private static final DataClassRowMapper<Recollection> RECOLLECTIONS =
            new DataClassRowMapper<>(Recollection.class);

    private final JdbcTemplate db;

    InventorySealSourceRepository(JdbcTemplate db) {
        this.db = db;
    }

    Source<InventoryTaskRepository.Task> task(long id) {
        return db.query(TASK, TASK_SOURCE, id).stream().findFirst()
                .orElseThrow(() -> new InventoryFailure(404, "INVENTORY_REVIEW_TASK_NOT_FOUND"));
    }

    List<Source<InventoryTaskRepository.Item>> items(long taskId) {
        return db.query(ITEMS, ITEM_SOURCE, taskId);
    }

    Source<InventorySelectionRepository.Review> review(long itemId, long generation) {
        return db.query(REVIEW + " WHERE item_id=? AND recheck_generation=? FOR SHARE",
                REVIEW_SOURCE, itemId, generation).stream().findFirst().orElse(null);
    }

    Source<InventorySelectionRepository.Review> acceptedReview(long taskId, long itemId) {
        return db.query(REVIEW + " WHERE task_id=? AND item_id=? AND review_status='ACCEPTED'"
                + " ORDER BY recheck_generation DESC LIMIT 1 FOR SHARE", REVIEW_SOURCE, taskId, itemId)
                .stream().findFirst().orElse(null);
    }

    List<Source<InventorySelectionRepository.Observation>> observations(long taskId) {
        return db.query(OBSERVATIONS, OBSERVATION_SOURCE, taskId);
    }

    List<Long> missingReasonIds(long taskId) {
        return db.queryForList("""
                SELECT id FROM fams_inventory_unobserved_reason WHERE task_id=? AND reason_kind='ASSET_NOT_FOUND'
                """, Long.class, taskId);
    }

    List<InventorySelectionRepository.Event> selectionHistory(long itemId) {
        return db.query(HISTORY, SELECTION_EVENT, itemId);
    }

    List<Source<InventoryReadinessRepository.Reason>> reasonHistory(long itemId) {
        return db.query(REASONS, REASON_SOURCE, itemId);
    }

    boolean hasUnobservedReason(long taskId, long itemId, long generation) {
        return !db.queryForList("""
                SELECT id FROM fams_inventory_unobserved_reason WHERE task_id=? AND item_id=?
                  AND recheck_generation=? FOR SHARE
                """, Long.class, taskId, itemId, generation).isEmpty();
    }

    LineageEvent event(long itemId, long generation, long version, String status) {
        return db.query("""
                SELECT observation_id, verified_observed_at, movement_digest
                FROM fams_inventory_selection_event WHERE item_id=? AND recheck_generation=?
                  AND review_version=? AND review_status=? FOR SHARE
                """, EVENT, itemId, generation, version, status).stream().findFirst().orElse(null);
    }

    boolean hasItemlessRecollection(long observationId) {
        return !db.queryForList("""
                SELECT l.counter_observation_id FROM fams_inventory_finding_recollection l
                JOIN fams_inventory_review_subject s ON s.observation_id=l.observation_id AND s.dimension='TIME'
                  AND s.version=l.decision_version AND s.subject_status='CLOSED' AND s.method='RECOLLECTED'
                WHERE l.observation_id=? FOR SHARE
                """, Long.class, observationId).isEmpty();
    }

    boolean hasNormalAcceptance(long observationId) {
        return !db.queryForList("""
                SELECT observation_id FROM fams_inventory_review_subject WHERE observation_id=?
                  AND dimension='NORMAL' AND subject_status='CLOSED' AND method='ACCEPT_NORMAL' FOR SHARE
                """, Long.class, observationId).isEmpty();
    }

    List<InventorySelectionRepository.Subject> subjects(long observationId) {
        return db.query("""
                SELECT observation_id, dimension, task_id, item_id, recheck_generation, subject_status,
                       method, reason, evidence, reviewer_account_id, reviewer_username, reviewed_at, version
                FROM fams_inventory_review_subject WHERE observation_id=?
                """, SUBJECTS, observationId);
    }

    List<InventorySelectionRepository.Decision> decisions(long observationId) {
        return db.query("""
                SELECT id, task_id, observation_id, dimension, before_version, after_version, method, subject_status,
                       reason, evidence, reviewed_asset_version, actor_account_id, actor_username, occurred_at
                FROM fams_inventory_review_decision WHERE observation_id=?
                """, DECISIONS, observationId);
    }

    List<InventorySelectionRepository.TransferLink> transfers(long observationId) {
        return db.query("""
                SELECT observation_id, dimension, decision_version, transfer_id, transfer_item_id, created_at
                FROM fams_inventory_review_transfer WHERE observation_id=?
                """, TRANSFERS, observationId);
    }

    List<InventorySelectionRepository.RepairLink> repairs(long observationId) {
        return db.query("""
                SELECT observation_id, dimension, decision_version, repair_id, created_at
                FROM fams_inventory_review_repair WHERE observation_id=?
                """, REPAIRS, observationId);
    }

    List<InventorySelectionRepository.Disposition> dispositions(long observationId) {
        return db.query("""
                SELECT observation_id, task_id, item_id, recheck_generation, counter_observation_id,
                       counter_review_version, disposition, reviewed_asset_version, context_digest, reason, evidence,
                       actor_account_id, actor_username, recorded_at, version
                FROM fams_inventory_evidence_disposition WHERE observation_id=?
                """, DISPOSITION, observationId);
    }

    List<FindingLink> findingLinks(long observationId) {
        return db.query("""
                SELECT observation_id, dimension, decision_version, task_id, link_kind, asset_id,
                       inbound_receipt_id, owner_version, created_at
                FROM fams_inventory_finding_link WHERE observation_id=?
                """, FINDING_LINKS, observationId);
    }

    List<Recollection> recollections(long observationId) {
        return db.query("""
                SELECT observation_id, dimension, decision_version, task_id, counter_observation_id,
                       counter_observed_at, created_at
                FROM fams_inventory_finding_recollection WHERE observation_id=?
                """, RECOLLECTIONS, observationId);
    }

    InventorySelectionRepository.Receipt receipt(long taskId, long actorId, UUID key) {
        return db.query("""
                SELECT payload_sha256, CAST(response_json AS CHAR) AS response_json
                FROM fams_inventory_review_receipt
                WHERE task_id=? AND actor_account_id=? AND operation='SEAL' AND request_id=?
                """, RECEIPT, taskId, actorId, key.toString()).stream().findFirst().orElse(null);
    }

    private static <T> RowMapper<Source<T>> source(Class<T> type) {
        var mapper = new DataClassRowMapper<>(type);
        return (rs, rowNum) -> new Source<>(mapper.mapRow(rs, rowNum), SNAPSHOT.mapRow(rs, rowNum));
    }

    record Source<T>(T data, Map<String, Object> snapshot) {
        Map<String, Object> copySnapshot() {
            return new LinkedHashMap<>(snapshot);
        }
    }

    record LineageEvent(long observationId, LocalDateTime verifiedObservedAt, String movementDigest) {}

    record FindingLink(long observationId, String dimension, long decisionVersion, long taskId,
            String linkKind, long assetId, Long inboundReceiptId, long ownerVersion, LocalDateTime createdAt) {}

    record Recollection(long observationId, String dimension, long decisionVersion, long taskId,
            long counterObservationId, LocalDateTime counterObservedAt, LocalDateTime createdAt) {}
}
