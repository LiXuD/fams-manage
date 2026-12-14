package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Objects;

@Repository
@Profile("fams-product")
class InventoryLateRegistrationRepository {
    private static final DataClassRowMapper<Observation> OBSERVATION = new DataClassRowMapper<>(Observation.class);
    private static final DataClassRowMapper<Seal> SEAL = new DataClassRowMapper<>(Seal.class);
    private final JdbcTemplate db;
    private final InventoryLateRepository late;

    InventoryLateRegistrationRepository(JdbcTemplate db, InventoryLateRepository late) {
        this.db = db;
        this.late = late;
    }

    Observation observation(long taskId, long observationId) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT item_id, raw_observed_at, calibrated_observed_at, received_at, outcome, facts_json, fact_sha256
                FROM fams_inventory_observation WHERE task_id=? AND id=? FOR SHARE
                """, OBSERVATION, taskId, observationId));
    }

    boolean alreadyRegistered(long observationId) {
        return !db.queryForList("""
                SELECT observation_id FROM fams_inventory_late_case WHERE observation_id=? FOR SHARE
                """, Long.class, observationId).isEmpty();
    }

    Seal seal(long taskId) {
        return db.query("""
                SELECT report_sha256,created_at FROM fams_inventory_sealed_report WHERE task_id=? FOR SHARE
                """, SEAL, taskId).stream().findFirst().orElse(null);
    }

    long assetId(long taskId, long itemId) {
        var assetId = late.sharedAssetId(taskId, itemId);
        if (assetId == null) {
            throw new EmptyResultDataAccessException(1);
        }
        return assetId;
    }

    String sealedItem(long taskId, long itemId) {
        return db.queryForList("""
                SELECT snapshot_json FROM fams_inventory_sealed_item WHERE task_id=? AND item_id=? FOR SHARE
                """, String.class, taskId, itemId).stream().findFirst().orElse(null);
    }

    String factHash(long taskId, long observationId) {
        return db.queryForObject("""
                SELECT fact_sha256 FROM fams_inventory_observation WHERE id=? AND task_id=? FOR SHARE
                """, String.class, observationId, taskId);
    }

    record Observation(Long itemId, LocalDateTime rawObservedAt, LocalDateTime calibratedObservedAt,
            LocalDateTime receivedAt, String outcome, String factsJson, String factSha256) {}

    record Seal(String reportSha256, LocalDateTime createdAt) {}
}
