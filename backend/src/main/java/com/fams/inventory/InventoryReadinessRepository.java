package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Reads collection readiness, unobserved reasons, and their existing command receipts. */
@Repository
@Profile("fams-product")
class InventoryReadinessRepository {
    private static final DataClassRowMapper<ItemReadiness> ITEM = new DataClassRowMapper<>(ItemReadiness.class);
    private static final DataClassRowMapper<MissingReason> MISSING = new DataClassRowMapper<>(MissingReason.class);
    private static final DataClassRowMapper<Reason> REASON = new DataClassRowMapper<>(Reason.class);
    private static final DataClassRowMapper<InventorySelectionRepository.Receipt> RECEIPT =
            new DataClassRowMapper<>(InventorySelectionRepository.Receipt.class);
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;

    InventoryReadinessRepository(JdbcTemplate db) {
        this.db = db;
        this.named = new NamedParameterJdbcTemplate(db);
    }

    List<ItemReadiness> items(long taskId, int size, int offset) {
        return db.query("""
                SELECT i.id, i.task_id, i.asset_id, i.asset_version, i.snapshot_json, i.executor_account_id,
                       i.assignment_version, i.result_count, i.recheck_generation, r.review_status,
                       r.version AS review_version, n.reason_kind, n.reason, n.evidence, n.actor_username, n.recorded_at,
                       (SELECT COUNT(*) FROM fams_inventory_observation o
                        WHERE o.task_id=i.task_id AND o.item_id=i.id AND o.recheck_generation=i.recheck_generation
                          AND o.outcome<>'EXPIRED') AS valid_raw_count
                FROM fams_inventory_item i
                LEFT JOIN fams_inventory_item_review r ON r.item_id=i.id AND r.recheck_generation=i.recheck_generation
                LEFT JOIN fams_inventory_unobserved_reason n
                  ON n.item_id=i.id AND n.recheck_generation=i.recheck_generation
                WHERE i.task_id=? ORDER BY i.asset_id LIMIT ? OFFSET ?
                """, ITEM, taskId, size, offset);
    }

    List<MissingReason> missingReasons(long taskId, List<Long> itemIds) {
        if (itemIds.isEmpty()) {
            return List.of();
        }
        return named.query("""
                SELECT id,item_id,recheck_generation,reason FROM fams_inventory_unobserved_reason
                WHERE task_id=:task AND item_id IN (:items) AND reason_kind='ASSET_NOT_FOUND'
                ORDER BY item_id,recheck_generation
                """, new MapSqlParameterSource("task", taskId).addValue("items", itemIds), MISSING);
    }

    List<Reason> reasonHistory(long taskId, long itemId, int size, int offset) {
        return db.query("""
                SELECT id, task_id, item_id, recheck_generation, reason_kind, reason, evidence,
                       reviewed_asset_version, actor_account_id, actor_username, recorded_at
                FROM fams_inventory_unobserved_reason WHERE task_id=? AND item_id=?
                ORDER BY recheck_generation DESC LIMIT ? OFFSET ?
                """, REASON, taskId, itemId, size, offset);
    }

    long reasonCount(long taskId, long itemId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_inventory_unobserved_reason WHERE task_id=? AND item_id=?",
                Long.class, taskId, itemId));
    }

    Long missingReasonGeneration(long reasonId, long taskId, long itemId) {
        return db.queryForList("""
                SELECT recheck_generation FROM fams_inventory_unobserved_reason
                WHERE id=? AND task_id=? AND item_id=? AND reason_kind='ASSET_NOT_FOUND' FOR SHARE
                """, Long.class, reasonId, taskId, itemId).stream().findFirst().orElse(null);
    }

    InventorySelectionRepository.Receipt receipt(long taskId, long actorId, String operation, UUID key) {
        return db.query("""
                SELECT payload_sha256, CAST(response_json AS CHAR) AS response_json
                FROM fams_inventory_review_receipt
                WHERE task_id=? AND actor_account_id=? AND operation=? AND request_id=?
                """, RECEIPT, taskId, actorId, operation, key.toString()).stream().findFirst().orElse(null);
    }

    long observationCount(long taskId, long itemId, long generation) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT COUNT(*) FROM fams_inventory_observation
                WHERE task_id=? AND item_id=? AND recheck_generation=? AND outcome<>'EXPIRED'
                """, Long.class, taskId, itemId, generation));
    }

    boolean hasRoundResult(long itemId, long generation) {
        return !db.queryForList("SELECT item_id FROM fams_inventory_round_result WHERE item_id=? AND recheck_generation=?",
                Long.class, itemId, generation).isEmpty();
    }

    boolean hasAcceptedSelection(long itemId, long generation) {
        return !db.queryForList("""
                SELECT item_id FROM fams_inventory_selection_event
                WHERE item_id=? AND recheck_generation=? AND review_status='ACCEPTED' LIMIT 1
                """, Long.class, itemId, generation).isEmpty();
    }

    long incompleteCount(long taskId) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT COUNT(*) FROM fams_inventory_item i
                LEFT JOIN fams_inventory_round_result r
                  ON r.item_id=i.id AND r.recheck_generation=i.recheck_generation
                LEFT JOIN fams_inventory_item_review v
                  ON v.item_id=i.id AND v.recheck_generation=i.recheck_generation
                LEFT JOIN fams_inventory_unobserved_reason n
                  ON n.item_id=i.id AND n.recheck_generation=i.recheck_generation
                WHERE i.task_id=? AND r.observation_id IS NULL
                  AND (v.review_status IS NULL OR v.review_status<>'NOT_OBSERVED' OR n.id IS NULL)
                """, Long.class, taskId));
    }

    long unobservedCount(long taskId) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT COUNT(*) FROM fams_inventory_item i JOIN fams_inventory_unobserved_reason n
                  ON n.item_id=i.id AND n.recheck_generation=i.recheck_generation WHERE i.task_id=?
                """, Long.class, taskId));
    }

    long itemCount(long taskId) {
        return Objects.requireNonNull(
                db.queryForObject("SELECT COUNT(*) FROM fams_inventory_item WHERE task_id=?", Long.class, taskId));
    }

    record ItemReadiness(
            long id, long taskId, long assetId, long assetVersion, String snapshotJson, Long executorAccountId,
            long assignmentVersion, long resultCount, long recheckGeneration, String reviewStatus, Long reviewVersion,
            String reasonKind, String reason, String evidence, String actorUsername, LocalDateTime recordedAt,
            long validRawCount) {}

    record MissingReason(long id, long itemId, long recheckGeneration, String reason) {}

    record Reason(
            long id, long taskId, long itemId, long recheckGeneration, String reasonKind, String reason, String evidence,
            long reviewedAssetVersion, long actorAccountId, String actorUsername, LocalDateTime recordedAt) {}
}
