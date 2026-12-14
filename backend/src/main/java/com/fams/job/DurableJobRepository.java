package com.fams.job;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Locked rows used to submit, acquire and validate durable work. */
@Repository
@Profile("fams-product")
public class DurableJobRepository {
    record Submission(String id, String jobStatus, String businessReference, String requestSha256) {}
    record Candidate(String id, String businessReference, long actorAccountId, long executionGeneration,
            int attempts) {}
    record Lease(String jobStatus, String leaseOwner, String jobKind, String businessReference, long actorAccountId,
            long executionGeneration, LocalDateTime leaseUntil, int attempts) {}

    private static final DataClassRowMapper<Submission> SUBMISSION = new DataClassRowMapper<>(Submission.class);
    private static final DataClassRowMapper<Candidate> CANDIDATE = new DataClassRowMapper<>(Candidate.class);
    private static final DataClassRowMapper<Lease> LEASE = new DataClassRowMapper<>(Lease.class);

    private final JdbcTemplate db;

    public DurableJobRepository(JdbcTemplate db) {
        this.db = db;
    }

    Submission lockSubmission(long actorId, String kind, String key) {
        return Objects.requireNonNull(db.queryForObject("""
                SELECT id,job_status,business_reference,request_sha256 FROM fams_durable_job
                WHERE actor_account_id=? AND job_kind=? AND request_key=? FOR UPDATE
                """, SUBMISSION, actorId, kind, key));
    }

    Candidate lockCandidate(String kind, Instant now) {
        var at = Timestamp.from(now);
        return db.query("""
                SELECT id,business_reference,actor_account_id,execution_generation,attempts
                FROM fams_durable_job WHERE job_kind=? AND
                    ((job_status IN ('QUEUED','RETRY_WAIT') AND next_attempt_at<=?)
                     OR (job_status='RUNNING' AND lease_until<=?))
                ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, CANDIDATE, kind, at, at).stream().findFirst().orElse(null);
    }

    Lease lockLease(UUID id) {
        return db.query("""
                SELECT job_status,lease_owner,job_kind,business_reference,actor_account_id,
                       execution_generation,lease_until,attempts
                FROM fams_durable_job WHERE id=? FOR UPDATE
                """, LEASE, id.toString()).stream().findFirst().orElse(null);
    }
}
