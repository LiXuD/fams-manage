package com.fams.reminder;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Objects;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("fams-product")
class DutyRepository {
    record LockedAssignment(long id, long sequenceNo) {}
    record ActiveAssignment(long sequenceNo, long primaryAccountId, Long backupAccountId,
            LocalDateTime effectiveAt, String primaryName, String backupName) {}
    record Replay(String payloadSha256, String responseBodyJson) {}

    private static final String ACTIVE_MEMBER =
            " SELECT a.id FROM fams_system_account a"
            + " JOIN fams_employee e ON e.id=a.employee_id"
            + " JOIN fams_organization o ON o.id=e.organization_id"
            + " JOIN fams_account_role r ON r.account_id=a.id AND r.role_code=?"
            + " WHERE a.id=? AND a.status='ENABLED' AND a.initial_password_required=FALSE"
            + " AND e.status='ACTIVE' AND o.status='ACTIVE'";
    private static final String ACTIVE_ROW =
            " SELECT d.sequence_no,d.primary_account_id,d.backup_account_id,d.effective_at,"
            + " p.name primary_name,b.name backup_name FROM fams_duty_assignment d"
            + " JOIN fams_system_account pa ON pa.id=d.primary_account_id"
            + " JOIN fams_employee p ON p.id=pa.employee_id"
            + " LEFT JOIN fams_system_account ba ON ba.id=d.backup_account_id"
            + " LEFT JOIN fams_employee b ON b.id=ba.employee_id"
            + " WHERE d.role_code=? AND d.duty_status='ACTIVE'";

    private static final DataClassRowMapper<LockedAssignment> LOCKED = new DataClassRowMapper<>(LockedAssignment.class);
    private static final DataClassRowMapper<ActiveAssignment> ACTIVE = new DataClassRowMapper<>(ActiveAssignment.class);
    private static final DataClassRowMapper<Replay> REPLAY = new DataClassRowMapper<>(Replay.class);

    private final JdbcTemplate db;

    DutyRepository(JdbcTemplate db) {
        this.db = db;
    }

    LockedAssignment lockActive(String roleCode) {
        return db.query("""
                SELECT id,sequence_no FROM fams_duty_assignment
                WHERE role_code=? AND duty_status='ACTIVE' FOR UPDATE
                """, LOCKED, roleCode).stream().findFirst().orElse(null);
    }

    long assignmentId(String roleCode, long sequence) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT id FROM fams_duty_assignment WHERE role_code=? AND sequence_no=?
                """, Long.class, roleCode, sequence));
    }

    ActiveAssignment activeAssignment(String roleCode) {
        return db.query(ACTIVE_ROW, ACTIVE, roleCode).stream().findFirst().orElse(null);
    }

    boolean isMember(String roleCode, long accountId) {
        return !db.queryForList(ACTIVE_MEMBER, Long.class, roleCode, accountId).isEmpty();
    }

    Replay findReplay(long actorId, String operation, String key, Instant now) {
        return db.query("""
                SELECT payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=? AND expires_at>?
                """, REPLAY, actorId, operation, key, Timestamp.from(now)).stream().findFirst().orElse(null);
    }
}
