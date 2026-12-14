package com.fams.requisition;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Repository
@Profile("fams-product")
class BusinessResultNoticeRepository {
    record NoticeRow(long id, String businessType, long businessId, long itemId, String contentJson,
            String createdAt, boolean read, boolean reviewRequested) {}

    record ReviewRequestRow(long id, long executionId, long businessId, String businessType,
            String recipient, String detailJson, String occurredAt) {}

    record ObjectionTarget(long executionId, String businessType, long businessId) {}

    record Replay(String payloadSha256, String responseBodyJson) {}

    private static final DataClassRowMapper<ObjectionTarget> TARGET = new DataClassRowMapper<>(ObjectionTarget.class);
    private static final DataClassRowMapper<Replay> REPLAY = new DataClassRowMapper<>(Replay.class);

    private static final String RECIPIENT_FILTER =
            " FROM fams_business_result_notice n WHERE n.recipient_employee_id=?";
    private static final String OWNED_NOTICE_FILTER =
            " FROM fams_business_result_notice WHERE id=? AND recipient_employee_id=? FOR UPDATE";
    private static final String REVIEW_FILTER = """
             FROM fams_business_result_notice n
             JOIN fams_employee r ON r.id=n.recipient_employee_id
             JOIN fams_todo t ON t.business_type=n.business_type AND t.business_id=n.business_id
                AND t.todo_type='PROXY_RECEIPT_REVIEW' AND t.closed_at IS NULL
             JOIN fams_audit_event a ON a.resource_type='BUSINESS_RESULT_NOTICE'
                AND a.resource_id=n.id AND a.action='RESULT_NOTICE_OBJECTION'
                AND a.id=(SELECT MAX(x.id) FROM fams_audit_event x
                    WHERE x.resource_type='BUSINESS_RESULT_NOTICE' AND x.resource_id=n.id
                        AND x.action='RESULT_NOTICE_OBJECTION')
             WHERE n.execution_type='PROXY_CONFIRMATION' AND n.business_type IN ('REQUISITION','TRANSFER','REPAIR')
            """;

    private final JdbcTemplate db;

    BusinessResultNoticeRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<NoticeRow> notices(long employeeId, int pageSize, int offset) {
        return db.query("""
                SELECT n.id,n.business_type,n.business_id,n.item_id,n.content_json,n.created_at,n.read_at,
                    EXISTS (SELECT 1 FROM fams_audit_event e WHERE e.resource_type='BUSINESS_RESULT_NOTICE'
                        AND e.resource_id=n.id AND e.action='RESULT_NOTICE_OBJECTION') AS review_requested
                """ + RECIPIENT_FILTER + " ORDER BY n.id DESC LIMIT ? OFFSET ?",
                // Preserve the historical JDBC timestamp text in the response.
                (rs, index) -> new NoticeRow(rs.getLong("id"), rs.getString("business_type"),
                        rs.getLong("business_id"), rs.getLong("item_id"), rs.getString("content_json"),
                        rs.getObject("created_at").toString(), rs.getObject("read_at") != null,
                        rs.getBoolean("review_requested")),
                employeeId, pageSize, offset);
    }

    long countNotices(long employeeId) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + RECIPIENT_FILTER, Long.class, employeeId));
    }

    long countUnread(long employeeId) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + RECIPIENT_FILTER + " AND n.read_at IS NULL",
                Long.class, employeeId));
    }

    List<ReviewRequestRow> reviewRequests(int pageSize, int offset) {
        return db.query("""
                SELECT n.id,n.execution_id,n.business_id,n.business_type,r.name AS recipient,a.detail_json,a.occurred_at
                """ + REVIEW_FILTER + " ORDER BY a.id DESC LIMIT ? OFFSET ?",
                (rs, index) -> new ReviewRequestRow(rs.getLong("id"), rs.getLong("execution_id"),
                        rs.getLong("business_id"), rs.getString("business_type"), rs.getString("recipient"),
                        rs.getString("detail_json"), rs.getObject("occurred_at").toString()),
                pageSize, offset);
    }

    long countReviewRequests() {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + REVIEW_FILTER, Long.class));
    }

    boolean lockOwnedNotice(long id, long employeeId) {
        return !db.queryForList("SELECT id" + OWNED_NOTICE_FILTER, Long.class, id, employeeId).isEmpty();
    }

    ObjectionTarget lockObjectionTarget(long id, long employeeId) {
        return db.query("SELECT execution_id,business_type,business_id" + OWNED_NOTICE_FILTER,
                TARGET, id, employeeId).stream().findFirst().orElse(null);
    }

    void markRead(long id, long employeeId) {
        db.update("""
                UPDATE fams_business_result_notice SET read_at=COALESCE(read_at,CURRENT_TIMESTAMP(3))
                WHERE id=? AND recipient_employee_id=?
                """, id, employeeId);
    }

    void removeExpiredReplay(long actorId, String key, Instant time) {
        db.update("""
                DELETE FROM fams_idempotency_record WHERE actor_account_id=?
                AND operation_id='requestBusinessResultReview' AND idempotency_key=? AND expires_at<=?
                """, actorId, key, time);
    }

    Replay lockReplay(long actorId, String key) {
        return db.query("""
                SELECT payload_sha256,response_body_json FROM fams_idempotency_record WHERE actor_account_id=?
                AND operation_id='requestBusinessResultReview' AND idempotency_key=? FOR UPDATE
                """, REPLAY, actorId, key).stream().findFirst().orElse(null);
    }

    void openReview(ObjectionTarget notice, Instant time) {
        db.update("""
                INSERT INTO fams_todo (pool_type,assignee_account_id,business_type,business_id,
                    todo_type,todo_status,opened_at)
                VALUES ('ASSET_ADMIN',NULL,?,?,'PROXY_RECEIPT_REVIEW','OPEN',?) ON DUPLICATE KEY UPDATE id=id
                """, notice.businessType(), notice.businessId(), time);
    }

    void insertObjectionAudit(UUID requestId, long actorId, String role, long noticeId, Instant time, String detailJson) {
        db.update("""
                INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,
                    resource_type,resource_id,before_version,after_version,occurred_at,detail_json)
                VALUES (?,?,?,'RESULT_NOTICE_OBJECTION','BUSINESS_RESULT_NOTICE',?,0,0,?,?)
                """, requestId.toString(), actorId, role, noticeId, time, detailJson);
    }

    void saveReplay(long actorId, String key, String hash, String responseJson, long noticeId,
            Instant createdAt, Instant completedAt, Instant expiresAt) {
        db.update("""
                INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,
                    payload_sha256,result_status,http_status,response_body_json,resource_type,resource_id,
                    resource_version,created_at,completed_at,expires_at)
                VALUES (?,'requestBusinessResultReview',?,?,'SUCCEEDED',200,?,'BUSINESS_RESULT_NOTICE',?,0,?,?,?)
                """, actorId, key, hash, responseJson, noticeId, createdAt, completedAt, expiresAt);
    }
}
