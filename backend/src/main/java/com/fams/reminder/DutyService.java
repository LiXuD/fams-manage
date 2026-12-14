package com.fams.reminder;

import com.fams.auth.Role;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * On-duty notification contacts for the two shared pools. A duty person only receives escalated notices and
 * never gains approval or processing rights, so this is notification metadata over the existing pools. Each
 * change replaces the active row as an immutable chain so later escalation stays attributable to who was on duty.
 */
@Service
@Profile("fams-product")
public class DutyService {
    private static final String OPERATION = "replaceDutyAssignment";
    private static final List<String> POOLS = List.of("ASSET_ADMIN", "WAREHOUSE_OPERATOR");
    private final JdbcTemplate db;
    private final DutyRepository repository;
    private final ObjectMapper json;
    private final Clock clock;

    DutyService(JdbcTemplate db, DutyRepository repository, ObjectMapper json, Clock clock) {
        this.db = db;
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    public record DutyAccount(String id, String name, boolean active) {}

    public record DutyAssignment(String roleCode, String version, DutyAccount primary,
            DutyAccount backup, OffsetDateTime effectiveAt) {}

    public record DutyAssignmentList(List<DutyAssignment> items) {
        public DutyAssignmentList { items = List.copyOf(items); }
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public DutyAssignmentList current(long accountId) {
        var roles = roles(accountId);
        var administrator = roles.contains(Role.SYSTEM_ADMIN) || roles.contains(Role.ASSET_ADMIN);
        List<DutyAssignment> items = new ArrayList<>();
        for (var pool : administrator ? POOLS : List.of("WAREHOUSE_OPERATOR")) {
            var row = read(pool);
            if (row != null) {
                items.add(row);
            }
        }
        return new DutyAssignmentList(items);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public DutyAssignment replace(long actorId, UUID requestId, String roleCode,
            long primaryAccountId, Long backupAccountId, long expectedVersion, String key) {
        if (!POOLS.contains(roleCode) || primaryAccountId < 1
                || (backupAccountId != null && backupAccountId == primaryAccountId)) {
            throw new ReminderFailure(400, "DUTY_ASSIGNMENT_INVALID");
        }
        var digest = digest(roleCode, expectedVersion, primaryAccountId, backupAccountId);
        var replay = replay(actorId, key, digest);
        if (replay != null) {
            return replay;
        }
        var locked = repository.lockActive(roleCode);
        Long previousId = locked == null ? null : locked.id();
        long sequence = locked == null ? 0L : locked.sequenceNo();
        if (sequence != expectedVersion) {
            throw new ReminderFailure(409, "DUTY_VERSION_CONFLICT");
        }
        requireMember(roleCode, primaryAccountId);
        if (backupAccountId != null) {
            requireMember(roleCode, backupAccountId);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (previousId != null && db.update(" UPDATE fams_duty_assignment SET duty_status='SUPERSEDED',"
                + " superseded_at=? WHERE id=? AND duty_status='ACTIVE'", Timestamp.from(now), previousId) != 1) {
            throw new ReminderFailure(409, "DUTY_VERSION_CONFLICT");
        }
        db.update(" INSERT INTO fams_duty_assignment(role_code,sequence_no,primary_account_id,"
                + "backup_account_id,duty_status,effective_at,created_by,created_at)"
                + " VALUES (?,?,?,?, 'ACTIVE',?,?,?)", roleCode, sequence + 1, primaryAccountId,
                backupAccountId, Timestamp.from(now), actorId, Timestamp.from(now));
        long created = repository.assignmentId(roleCode, sequence + 1);
        audit(actorId, requestId, roleCode, created, sequence, now);
        var result = read(roleCode);
        record(actorId, key, digest, result, created, sequence + 1, now);
        return result;
    }

    private Set<Role> roles(long accountId) {
        Set<Role> roles = new HashSet<>();
        db.queryForList("SELECT role_code FROM fams_account_role WHERE account_id=?", String.class, accountId)
                .forEach(code -> roles.add(Role.valueOf(code)));
        return roles;
    }

    private DutyAssignment read(String roleCode) {
        var row = repository.activeAssignment(roleCode);
        if (row == null) {
            return null;
        }
        long primaryId = row.primaryAccountId();
        Long backupId = row.backupAccountId();
        return new DutyAssignment(roleCode, Long.toString(row.sequenceNo()),
                new DutyAccount(Long.toString(primaryId), row.primaryName(), isMember(roleCode, primaryId)),
                backupId == null ? null : new DutyAccount(Long.toString(backupId), row.backupName(),
                        isMember(roleCode, backupId)),
                row.effectiveAt().atOffset(ZoneOffset.UTC));
    }

    private boolean isMember(String roleCode, long accountId) {
        return repository.isMember(roleCode, accountId);
    }

    private void requireMember(String roleCode, long accountId) {
        if (!isMember(roleCode, accountId)) {
            throw new ReminderFailure(409, "DUTY_MEMBER_INACTIVE");
        }
    }

    private DutyAssignment replay(long actorId, String key, String digest) {
        var row = repository.findReplay(actorId, OPERATION, key, clock.instant());
        if (row == null) {
            return null;
        }
        if (!digest.equals(row.payloadSha256())) {
            throw new ReminderFailure(409, "IDEMPOTENCY_PAYLOAD_CONFLICT");
        }
        return json.readValue(row.responseBodyJson(), DutyAssignment.class);
    }

    private void record(long actorId, String key, String digest, DutyAssignment result,
            long resourceId, long version, Instant now) {
        var moment = Timestamp.from(now);
        db.update(" INSERT INTO fams_idempotency_record(actor_account_id,operation_id,idempotency_key,"
                + "payload_sha256,result_status,http_status,response_body_json,resource_type,resource_id,"
                + "resource_version,created_at,completed_at,expires_at)"
                + " VALUES (?,?,?,?,'SUCCEEDED',200,?,'DUTY_ASSIGNMENT',?,?,?,?,?)", actorId, OPERATION,
                key, digest, json.writeValueAsString(result), resourceId, version, moment, moment,
                Timestamp.from(now.plus(Duration.ofHours(24))));
    }

    private void audit(long actorId, UUID requestId, String roleCode,
            long resourceId, long beforeVersion, Instant now) {
        db.update(" INSERT INTO fams_audit_event(request_id,actor_account_id,actor_role,action,resource_type,"
                + "resource_id,before_version,after_version,occurred_at,detail_json)"
                + " VALUES (?,?,'SYSTEM_ADMIN','DUTY_ASSIGNMENT_REPLACED','DUTY_ASSIGNMENT',?,?,?,?,?)",
                requestId.toString(), actorId, resourceId, beforeVersion, beforeVersion + 1,
                Timestamp.from(now), json.writeValueAsString(Map.of("roleCode", roleCode)));
    }

    private String digest(String roleCode, long version, long primaryAccountId, Long backupAccountId) {
        var canonical = "F1\n" + OPERATION + "\n" + roleCode + "\n" + version + "\n" + primaryAccountId
                + "\n" + (backupAccountId == null ? "" : backupAccountId);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
