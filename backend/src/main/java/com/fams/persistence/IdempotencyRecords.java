package com.fams.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Lock a single actor's operation receipt before the domain checks expiry and payload. */
public final class IdempotencyRecords {
    private IdempotencyRecords() { }

    public static <T> T lock(JdbcTemplate db, RowMapper<T> mapper, long accountId, String operation, String key) {
        return db.query("""
                SELECT id,expires_at,payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=? FOR UPDATE
                """, mapper, accountId, operation, key).stream().findFirst().orElse(null);
    }
}
