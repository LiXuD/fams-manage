package com.fams.inventory;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Data access for task lifecycle, published ranges and executor assignments. */
@Repository
@Profile("fams-product")
class InventoryTaskRepository {
    private static final String TASK_COLUMNS = """
            SELECT t.id,t.name,t.task_status,t.range_json,t.starts_at,t.due_at,t.timezone_id,t.parameter_version_id,
                   t.expected_count,t.captured_result_count,t.assignment_version,t.version,t.creator_account_id,
                   t.publisher_account_id,t.copied_from_task_id,t.created_at,t.updated_at,t.published_at,t.started_at,
                   t.ended_at,t.end_reason
            """;
    private static final String TASK_FROM = " FROM fams_inventory_task t";
    private static final String TASK_VISIBLE = " WHERE t.task_status<>'DELETED'";
    private static final String ASSIGNED_TASK_VISIBILITY = """
             AND EXISTS (
                 SELECT 1 FROM fams_inventory_item i JOIN fams_inventory_participant p
                     ON p.task_id=i.task_id AND p.account_id=i.executor_account_id
                 WHERE i.task_id=t.id AND i.executor_account_id=? AND p.revoked_at IS NULL
             )
            """;
    private static final String ITEM_COLUMNS = """
            SELECT i.id,i.task_id,i.asset_id,i.asset_version,i.snapshot_json,i.executor_account_id,
                   i.assignment_version,i.result_count,i.recheck_generation
            """;
    private static final String ITEM_FROM = " FROM fams_inventory_item i";
    private static final String ASSIGNED_ITEM_VISIBILITY = """
             AND i.executor_account_id=? AND EXISTS (
                 SELECT 1 FROM fams_inventory_participant p
                 WHERE p.task_id=i.task_id AND p.account_id=? AND p.revoked_at IS NULL
             )
            """;
    private static final DataClassRowMapper<Task> TASK = new DataClassRowMapper<>(Task.class);
    private static final DataClassRowMapper<Item> ITEM = new DataClassRowMapper<>(Item.class);
    private static final DataClassRowMapper<Participant> PARTICIPANT = new DataClassRowMapper<>(Participant.class);
    private static final DataClassRowMapper<DueTask> DUE = new DataClassRowMapper<>(DueTask.class);
    private static final DataClassRowMapper<Receipt> RECEIPT = new DataClassRowMapper<>(Receipt.class);

    private final JdbcTemplate db;

    InventoryTaskRepository(JdbcTemplate db) {
        this.db = db;
    }

    Task task(long id, boolean lock) {
        var task = findTask(id, lock);
        if (task == null) {
            throw new InventoryFailure(404, "INVENTORY_TASK_NOT_FOUND");
        }
        return task;
    }

    Task findTask(long id, boolean lock) {
        return db.query(TASK_COLUMNS + TASK_FROM + " WHERE t.id=?" + (lock ? " FOR UPDATE" : ""), TASK, id)
                .stream().findFirst().orElse(null);
    }

    Task lockedReviewTask(long id) {
        return db.query(TASK_COLUMNS + TASK_FROM + " WHERE t.id=? AND t.task_status NOT IN ('DRAFT','DELETED')"
                        + " FOR UPDATE", TASK, id)
                .stream().findFirst()
                .orElseThrow(() -> new InventoryFailure(404, "INVENTORY_REVIEW_TASK_NOT_FOUND"));
    }

    Item sharedItem(long taskId, long itemId) {
        return db.queryForObject(ITEM_COLUMNS + ITEM_FROM + " WHERE i.task_id=? AND i.id=? FOR SHARE",
                ITEM, taskId, itemId);
    }

    Rows<Task> visibleTasks(boolean admin, long accountId, int page, int size) {
        String scope = TASK_FROM + TASK_VISIBLE + (admin ? "" : ASSIGNED_TASK_VISIBILITY);
        var args = new ArrayList<Object>();
        if (!admin) {
            args.add(accountId);
        }
        long total = count(scope, args);
        args.add(size);
        args.add((page - 1) * size);
        return new Rows<>(db.query(TASK_COLUMNS + scope + " ORDER BY t.id DESC LIMIT ? OFFSET ?",
                TASK, args.toArray()), total);
    }

    Rows<Item> visibleItems(long taskId, boolean admin, long accountId, int page, int size) {
        String scope = ITEM_FROM + " WHERE i.task_id=?" + (admin ? "" : ASSIGNED_ITEM_VISIBILITY);
        var args = new ArrayList<Object>();
        args.add(taskId);
        if (!admin) {
            args.add(accountId);
            args.add(accountId);
        }
        long total = count(scope, args);
        if (total == 0) {
            return new Rows<>(List.of(), total);
        }
        args.add(size);
        args.add((page - 1) * size);
        return new Rows<>(db.query(ITEM_COLUMNS + scope + " ORDER BY i.id LIMIT ? OFFSET ?",
                ITEM, args.toArray()), total);
    }

    private long count(String scope, List<Object> args) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + scope, Long.class, args.toArray()));
    }

    Item lockedItem(long taskId, long itemId) {
        return db.query(ITEM_COLUMNS + ITEM_FROM + " WHERE i.id=? AND i.task_id=? FOR UPDATE", ITEM, itemId, taskId)
                .stream().findFirst().orElseThrow(() -> new InventoryFailure(404, "INVENTORY_ITEM_NOT_FOUND"));
    }

    List<Item> sharedReviewItems(long taskId, int size, long offset) {
        return db.query(ITEM_COLUMNS + ITEM_FROM + " WHERE i.task_id=? ORDER BY i.asset_id LIMIT ? OFFSET ? FOR SHARE",
                ITEM, taskId, size, offset);
    }

    Item findLockedReviewItem(long taskId, long itemId) {
        return db.query(ITEM_COLUMNS + ITEM_FROM + " WHERE i.task_id=? AND i.id=? FOR UPDATE", ITEM, taskId, itemId)
                .stream().findFirst().orElse(null);
    }

    Item itemForAsset(long taskId, String assetId) {
        return db.query(ITEM_COLUMNS + ITEM_FROM + " WHERE i.task_id=? AND i.asset_id=?", ITEM, taskId, assetId)
                .stream().findFirst().orElse(null);
    }

    Participant participant(long taskId, long accountId) {
        return db.query("SELECT revoked_at FROM fams_inventory_participant WHERE task_id=? AND account_id=?",
                PARTICIPANT, taskId, accountId).stream().findFirst().orElse(null);
    }

    boolean activeParticipant(long taskId, long accountId) {
        return !db.queryForList("""
                SELECT account_id FROM fams_inventory_participant
                WHERE task_id=? AND account_id=? AND revoked_at IS NULL
                """, Long.class, taskId, accountId).isEmpty();
    }

    boolean hasReview(long taskId) {
        return !db.queryForList("SELECT item_id FROM fams_inventory_item_review WHERE task_id=? LIMIT 1",
                Long.class, taskId).isEmpty();
    }

    boolean reviewed(long itemId, long generation) {
        return !db.queryForList("""
                SELECT item_id FROM fams_inventory_item_review WHERE item_id=? AND recheck_generation=?
                """, Long.class, itemId, generation).isEmpty();
    }

    boolean participantRevoked(long taskId, long accountId) {
        return db.queryForList("SELECT revoked_at FROM fams_inventory_participant WHERE task_id=? AND account_id=?",
                LocalDateTime.class, taskId, accountId).getFirst() != null;
    }

    DueTask lockedDueTask(Timestamp now) {
        return db.query("""
                SELECT id,version,publisher_account_id FROM fams_inventory_task
                WHERE task_status='READY' AND starts_at<=?
                ORDER BY starts_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, DUE, now).stream().findFirst().orElse(null);
    }

    Receipt lockedReceipt(long accountId, String operation, String key) {
        return db.query("""
                SELECT id,expires_at,payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=? FOR UPDATE
                """, RECEIPT, accountId, operation, key).stream().findFirst().orElse(null);
    }

    InventoryViews.InventoryPreviewDigest preview(InventoryInput.Range range, MessageDigest digest) {
        var predicate = InventoryRange.predicate(range);
        return rangeDigest("SELECT asset_id,asset_version,SHA2(CAST(snapshot_json AS CHAR),256) AS row_hash FROM "
                + InventoryRange.SOURCE + predicate.sql() + " ORDER BY asset_id", predicate.args(), digest);
    }

    void freezeItems(long taskId, InventoryInput.Range range) {
        var predicate = InventoryRange.predicate(range);
        var args = new ArrayList<Object>();
        args.add(taskId);
        args.addAll(predicate.args());
        // InnoDB REPEATABLE READ INSERT SELECT holds shared source locks until commit.
        // Import rollback locks assets first.
        db.update("INSERT INTO fams_inventory_item(task_id,asset_id,asset_version,snapshot_json)"
                + " SELECT ?,asset_id,asset_version,snapshot_json FROM "
                + InventoryRange.SOURCE + predicate.sql() + " ORDER BY asset_id", args.toArray());
    }

    InventoryViews.InventoryPreviewDigest frozenDigest(long taskId, MessageDigest digest) {
        return rangeDigest("""
                SELECT asset_id,asset_version,SHA2(CAST(snapshot_json AS CHAR),256) AS row_hash
                FROM fams_inventory_item WHERE task_id=? ORDER BY asset_id
                """, List.of(taskId), digest);
    }

    private InventoryViews.InventoryPreviewDigest rangeDigest(String sql, List<Object> args, MessageDigest digest) {
        long[] count = {0};
        db.query(sql, row -> {
            String line = row.getLong("asset_id") + ":" + row.getLong("asset_version")
                    + ":" + row.getString("row_hash");
            digest.update((line + "\n").getBytes(StandardCharsets.UTF_8));
            count[0]++;
        }, args.toArray());
        return new InventoryViews.InventoryPreviewDigest(count[0], HexFormat.of().formatHex(digest.digest()));
    }

    record Rows<T>(List<T> items, long total) {}

    record Task(long id, String name, String taskStatus, String rangeJson, LocalDateTime startsAt,
            LocalDateTime dueAt, String timezoneId, Long parameterVersionId, long expectedCount,
            long capturedResultCount, long assignmentVersion, long version, long creatorAccountId,
            Long publisherAccountId, Long copiedFromTaskId,
            LocalDateTime createdAt, LocalDateTime updatedAt, LocalDateTime publishedAt, LocalDateTime startedAt,
            LocalDateTime endedAt, String endReason) {}

    record Item(long id, long taskId, long assetId, long assetVersion, String snapshotJson, Long executorAccountId,
            long assignmentVersion, long resultCount, long recheckGeneration) {}

    record Participant(LocalDateTime revokedAt) {}

    record DueTask(long id, long version, long publisherAccountId) {}

    record Receipt(long id, LocalDateTime expiresAt, String payloadSha256, String responseBodyJson) {}
}
