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
class InventorySealRepository {
    private static final DataClassRowMapper<Report> REPORT = new DataClassRowMapper<>(Report.class);
    private static final DataClassRowMapper<Snapshot> SNAPSHOT = new DataClassRowMapper<>(Snapshot.class);
    private static final DataClassRowMapper<Processor> PROCESSOR = new DataClassRowMapper<>(Processor.class);
    private final JdbcTemplate db;

    InventorySealRepository(JdbcTemplate db) {
        this.db = db;
    }

    Report report(long taskId) {
        return db.query("""
                SELECT task_id, task_version, timezone_id, expected_count, accepted_count, not_observed_count,
                       captured_count, actor_account_id, actor_username, seal_reason, missing_sync_reason, sync_digest,
                       report_sha256, snapshot_json, created_at
                FROM fams_inventory_sealed_report WHERE task_id=? FOR SHARE
                """, REPORT, taskId).stream().findFirst().orElse(null);
    }

    Processor processor(long taskId) {
        return db.query("""
                SELECT actor_username,created_at FROM fams_inventory_sealed_report WHERE task_id=? FOR SHARE
                """, PROCESSOR, taskId).stream().findFirst().orElse(null);
    }

    List<Snapshot> snapshots(long taskId, Section section, int size, int offset) {
        return db.query("SELECT snapshot_json,snapshot_sha256 FROM " + section.table
                + " WHERE task_id=? ORDER BY " + section.order + " LIMIT ? OFFSET ? FOR SHARE",
                SNAPSHOT, taskId, size, offset);
    }

    long snapshotCount(long taskId, Section section) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM " + section.table + " WHERE task_id=? FOR SHARE", Long.class, taskId));
    }

    enum Section {
        ITEMS("fams_inventory_sealed_item", "asset_id"),
        EVIDENCE("fams_inventory_sealed_evidence", "observation_id"),
        SYNCHRONIZATION("fams_inventory_sealed_sync", "account_id");

        private final String table;
        private final String order;

        Section(String table, String order) {
            this.table = table;
            this.order = order;
        }
    }

    record Report(
            long taskId, long taskVersion, String timezoneId, long expectedCount, long acceptedCount,
            long notObservedCount, long capturedCount, long actorAccountId, String actorUsername, String sealReason,
            String missingSyncReason, String syncDigest, String reportSha256, String snapshotJson,
            LocalDateTime createdAt) {}

    record Snapshot(String snapshotJson, String snapshotSha256) {}

    record Processor(String actorUsername, LocalDateTime createdAt) {}
}
