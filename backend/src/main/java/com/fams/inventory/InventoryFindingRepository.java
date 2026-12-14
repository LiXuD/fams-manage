package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Repository
@Profile("fams-product")
class InventoryFindingRepository {
    private static final String DECISION_COLUMNS = """
            SELECT d.id,d.task_id,d.observation_id,d.dimension,d.before_version,d.after_version,d.method,
                   d.subject_status,d.reason,d.evidence,d.reviewed_asset_version,d.actor_account_id,
                   d.actor_username,d.occurred_at
            """;
    private static final DataClassRowMapper<InventorySelectionRepository.Decision> DECISION =
            new DataClassRowMapper<>(InventorySelectionRepository.Decision.class);
    private static final DataClassRowMapper<Link> LINK = new DataClassRowMapper<>(Link.class);
    private final JdbcTemplate db;

    InventoryFindingRepository(JdbcTemplate db) {
        this.db = db;
    }

    record DecisionLink(InventorySelectionRepository.Decision decision, Long assetId, Long inboundReceiptId,
            String linkKind, Long ownerVersion) {}

    record Recollection(InventorySelectionRepository.Decision decision, long counterObservationId,
            LocalDateTime counterObservedAt) {}

    record Link(String linkKind, long assetId, Long inboundReceiptId) {}

    List<DecisionLink> history(long observationId) {
        return db.query(DECISION_COLUMNS + """
                ,l.asset_id,l.inbound_receipt_id,l.link_kind,l.owner_version
                FROM fams_inventory_review_decision d LEFT JOIN fams_inventory_finding_link l
                  ON l.observation_id=d.observation_id AND l.dimension=d.dimension AND l.decision_version=d.after_version
                WHERE d.observation_id=? AND d.dimension='FINDING'
                ORDER BY d.after_version DESC LIMIT 100
                """, (row, index) -> new DecisionLink(DECISION.mapRow(row, index),
                        row.getObject("asset_id", Long.class), row.getObject("inbound_receipt_id", Long.class),
                        row.getString("link_kind"), row.getObject("owner_version", Long.class)), observationId);
    }

    List<Recollection> recollections(long observationId) {
        return db.query(DECISION_COLUMNS + """
                ,l.counter_observation_id,l.counter_observed_at
                FROM fams_inventory_finding_recollection l JOIN fams_inventory_review_decision d
                  ON d.observation_id=l.observation_id AND d.dimension=l.dimension AND d.after_version=l.decision_version
                WHERE l.observation_id=? ORDER BY l.decision_version DESC LIMIT 100
                """, (row, index) -> new Recollection(DECISION.mapRow(row, index),
                        row.getLong("counter_observation_id"), row.getObject("counter_observed_at", LocalDateTime.class)),
                observationId);
    }

    long historyCount(long observationId) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT COUNT(*) FROM fams_inventory_review_decision WHERE observation_id=? AND dimension='FINDING'
                """, Long.class, observationId));
    }

    Link lockedLatestLink(long observationId) {
        return db.query("""
                SELECT link_kind,asset_id,inbound_receipt_id FROM fams_inventory_finding_link
                WHERE observation_id=? ORDER BY decision_version DESC LIMIT 1 FOR UPDATE
                """, LINK, observationId).stream().findFirst().orElse(null);
    }

    boolean hasLockedLinkForAnotherObservation(long assetId, long observationId) {
        return !db.queryForList("""
                SELECT observation_id FROM fams_inventory_finding_link
                WHERE asset_id=? AND observation_id<>? LIMIT 1 FOR UPDATE
                """, Long.class, assetId, observationId).isEmpty();
    }
}
