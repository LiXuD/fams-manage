package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Loads supplemental evidence, decision history and linked sealed snapshots. */
@Repository
@Profile("fams-product")
class InventoryLateRepository {
    private static final String CASE_COLUMNS = """
            SELECT observation_id, task_id, comparison_kind, needs_review, report_sha256,
                   accepted_observation_id, snapshot_json, snapshot_sha256, created_at
            FROM fams_inventory_late_case
            """;
    private static final String DECISION_COLUMNS = """
            SELECT observation_id, decision_version, method, result, reason, evidence, linked_task_id,
                   actor_account_id, actor_username, decided_at
            FROM fams_inventory_late_decision
            """;
    private static final String DAMAGE_COLUMNS = """
            SELECT observation_id, version, damage_status, repair_id, repair_status, created_at, updated_at
            FROM fams_inventory_late_damage
            """;
    private static final String DAMAGE_DECISION_COLUMNS = """
            SELECT observation_id, before_version, after_version, method, damage_status, repair_id, repair_status,
                   reviewed_asset_version, reason, evidence, actor_account_id, actor_username, decided_at
            FROM fams_inventory_late_damage_decision
            """;
    private static final DataClassRowMapper<LateCase> CASE = new DataClassRowMapper<>(LateCase.class);
    private static final DataClassRowMapper<Decision> DECISION = new DataClassRowMapper<>(Decision.class);
    private static final DataClassRowMapper<Damage> DAMAGE = new DataClassRowMapper<>(Damage.class);
    private static final DataClassRowMapper<DamageDecision> DAMAGE_DECISION =
            new DataClassRowMapper<>(DamageDecision.class);
    private static final DataClassRowMapper<DamageOrigin> DAMAGE_ORIGIN = new DataClassRowMapper<>(DamageOrigin.class);
    private static final DataClassRowMapper<InventorySelectionRepository.Receipt> RECEIPT =
            new DataClassRowMapper<>(InventorySelectionRepository.Receipt.class);
    private final JdbcTemplate db;

    InventoryLateRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<LateCase> cases(long taskId, int size, int offset) {
        return db.query(CASE_COLUMNS + " WHERE task_id=? ORDER BY observation_id LIMIT ? OFFSET ? FOR SHARE",
                CASE, taskId, size, offset);
    }

    long caseCount(long taskId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_inventory_late_case WHERE task_id=? FOR SHARE", Long.class, taskId));
    }

    LateCase lateCase(long taskId, long observationId) {
        return db.query(CASE_COLUMNS + " WHERE task_id=? AND observation_id=? FOR SHARE", CASE, taskId, observationId)
                .stream().findFirst().orElse(null);
    }

    List<Decision> decisions(long observationId, int size, int offset) {
        return db.query(DECISION_COLUMNS + " WHERE observation_id=? ORDER BY decision_version LIMIT ? OFFSET ? FOR SHARE",
                DECISION, observationId, size, offset);
    }

    long decisionCount(long observationId) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT COUNT(*) FROM fams_inventory_late_decision WHERE observation_id=? FOR SHARE
                """, Long.class, observationId));
    }

    Decision latest(long observationId) {
        return db.query(DECISION_COLUMNS + " WHERE observation_id=? ORDER BY decision_version DESC LIMIT 1 FOR SHARE",
                DECISION, observationId).stream().findFirst().orElse(null);
    }

    Damage damage(long observationId, boolean exclusive) {
        return db.query(DAMAGE_COLUMNS + " WHERE observation_id=?" + (exclusive ? " FOR UPDATE" : " FOR SHARE"),
                DAMAGE, observationId).stream().findFirst().orElse(null);
    }

    DamageOrigin damageOrigin(long taskId, long observationId) {
        return db.query("""
                SELECT c.snapshot_json, c.snapshot_sha256, o.client_event_id, o.item_id,
                       o.raw_observed_at, o.facts_json, o.outcome
                FROM fams_inventory_late_case c JOIN fams_inventory_observation o
                  ON o.id=c.observation_id AND o.task_id=c.task_id
                WHERE c.task_id=? AND c.observation_id=? FOR SHARE
                """, DAMAGE_ORIGIN, taskId, observationId).stream().findFirst().orElse(null);
    }

    Long sharedAssetId(long taskId, long itemId) {
        return db.queryForList("""
                SELECT asset_id FROM fams_inventory_item WHERE task_id=? AND id=? FOR SHARE
                """, Long.class, taskId, itemId).stream().findFirst().orElse(null);
    }

    List<DamageDecision> damageDecisions(long observationId, int size, int offset) {
        return db.query(DAMAGE_DECISION_COLUMNS
                + " WHERE observation_id=? ORDER BY after_version LIMIT ? OFFSET ? FOR SHARE",
                DAMAGE_DECISION, observationId, size, offset);
    }

    long damageDecisionCount(long observationId) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT COUNT(*) FROM fams_inventory_late_damage_decision WHERE observation_id=?
                """, Long.class, observationId));
    }

    DamageDecision latestDamageDecision(long observationId) {
        return db.query(DAMAGE_DECISION_COLUMNS + " WHERE observation_id=? ORDER BY after_version DESC LIMIT 1 FOR SHARE",
                DAMAGE_DECISION, observationId).stream().findFirst().orElse(null);
    }

    String recheckResult(long observationId) {
        return db.queryForList("""
                SELECT result FROM fams_inventory_late_decision
                WHERE observation_id=? ORDER BY decision_version DESC LIMIT 1 FOR SHARE
                """, String.class, observationId).stream().findFirst().orElse("OPEN");
    }

    boolean todoOpen(long observationId) {
        return !db.queryForList("""
                SELECT id FROM fams_todo WHERE business_type='INVENTORY_LATE' AND business_id=?
                  AND todo_type IN ('LATE_EVIDENCE_REVIEW','LATE_DAMAGE_REPAIR') AND closed_at IS NULL FOR SHARE
                """, Long.class, observationId).isEmpty();
    }

    List<Long> pendingObservations(long taskId) {
        return db.queryForList("""
                SELECT o.id FROM fams_inventory_observation o
                WHERE o.task_id=? AND o.outcome IN ('LATE_REVIEW','TIME_REVIEW')
                  AND NOT EXISTS (SELECT 1 FROM fams_inventory_late_case c WHERE c.observation_id=o.id)
                  AND NOT EXISTS (SELECT 1 FROM fams_inventory_sealed_evidence s
                                   WHERE s.task_id=o.task_id AND s.observation_id=o.id)
                ORDER BY o.id LIMIT 100 FOR SHARE
                """, Long.class, taskId);
    }

    String sealedItem(long taskId, long taskVersion, long assetId) {
        return db.queryForList("""
                SELECT i.snapshot_json FROM fams_inventory_sealed_item i
                JOIN fams_inventory_sealed_report r ON r.task_id=i.task_id AND r.task_version=?
                WHERE i.task_id=? AND i.asset_id=? FOR SHARE
                """, String.class, taskVersion, taskId, assetId).stream().findFirst().orElse(null);
    }

    InventorySelectionRepository.Receipt receipt(long taskId, long actorId, String operation, UUID key) {
        return db.query("""
                SELECT payload_sha256, CAST(response_json AS CHAR) AS response_json
                FROM fams_inventory_review_receipt
                WHERE task_id=? AND actor_account_id=? AND operation=? AND request_id=? FOR SHARE
                """, RECEIPT, taskId, actorId, operation, key.toString()).stream().findFirst().orElse(null);
    }

    record LateCase(
            long observationId, long taskId, String comparisonKind, boolean needsReview, String reportSha256,
            Long acceptedObservationId, String snapshotJson, String snapshotSha256, LocalDateTime createdAt) {}

    record Decision(
            long observationId, long decisionVersion, String method, String result, String reason, String evidence,
            Long linkedTaskId, long actorAccountId, String actorUsername, LocalDateTime decidedAt) {}

    record Damage(long observationId, long version, String damageStatus, Long repairId, String repairStatus,
            LocalDateTime createdAt, LocalDateTime updatedAt) {}

    record DamageOrigin(String snapshotJson, String snapshotSha256, String clientEventId, Long itemId,
            LocalDateTime rawObservedAt, String factsJson, String outcome) {}

    record DamageDecision(long observationId, long beforeVersion, long afterVersion, String method,
            String damageStatus, long repairId, String repairStatus, Long reviewedAssetVersion, String reason,
            String evidence, long actorAccountId, String actorUsername, LocalDateTime decidedAt) {}
}
