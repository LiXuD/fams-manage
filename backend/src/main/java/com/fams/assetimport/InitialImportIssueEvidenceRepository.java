package com.fams.assetimport;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Profile("fams-product")
@Repository
class InitialImportIssueEvidenceRepository {
    record Subject(String batchId, int sheetRow, long operatorId, LocalDateTime resolvedAt) {}
    record Entry(long id, long recordedBy, String fieldName, String detail, LocalDateTime recordedAt) {}
    record Append(long issueId, long actorId, String key, String fieldName, String detail,
                  LocalDateTime recordedAt) {}

    private static final String SUBJECT = """
            SELECT i.batch_id,i.sheet_row,b.actor_account_id operator_id,i.resolved_at
            FROM fams_initial_import_issue i JOIN fams_asset_import_batch b ON b.id=i.batch_id
            WHERE i.id=:id
            """;

    private final JdbcClient db;

    InitialImportIssueEvidenceRepository(JdbcClient db) {
        this.db = db;
    }

    Optional<Subject> findSubject(long id, Long owner) {
        return db.sql(SUBJECT + " AND (:owner IS NULL OR b.actor_account_id=:owner)")
                .param("id", id).param("owner", owner).query(new DataClassRowMapper<>(Subject.class)).optional();
    }

    Optional<Subject> lockOwnedSubject(long id, long owner) {
        return db.sql(SUBJECT + " AND b.actor_account_id=:owner FOR UPDATE OF i")
                .param("id", id).param("owner", owner).query(new DataClassRowMapper<>(Subject.class)).optional();
    }

    Optional<String> currentErrors(Subject subject) {
        return db.sql("""
                SELECT errors_json FROM fams_asset_import_row
                WHERE batch_id=:batchId AND sheet_row=:sheetRow AND row_status='ERROR'
                """).paramSource(subject).query(String.class).optional();
    }

    List<Entry> history(long issueId, long beforeId, int limit) {
        return db.sql("""
                SELECT id,recorded_by,field_name,detail,recorded_at FROM fams_initial_import_issue_evidence
                WHERE issue_id=:issueId AND id<:beforeId ORDER BY id DESC LIMIT :limit
                """).param("issueId", issueId).param("beforeId", beforeId).param("limit", limit)
                .query(new DataClassRowMapper<>(Entry.class)).list();
    }

    Optional<Entry> replay(long issueId, long actorId, String key) {
        return db.sql("""
                SELECT id,recorded_by,field_name,detail,recorded_at FROM fams_initial_import_issue_evidence
                WHERE issue_id=:issueId AND recorded_by=:actorId AND request_key=:key
                """).param("issueId", issueId).param("actorId", actorId).param("key", key)
                .query(new DataClassRowMapper<>(Entry.class)).optional();
    }

    Entry append(Append append) {
        db.sql("""
                INSERT INTO fams_initial_import_issue_evidence
                    (issue_id,recorded_by,request_key,field_name,detail,recorded_at)
                VALUES (:issueId,:actorId,:key,:fieldName,:detail,:recordedAt)
                """).paramSource(append).update();
        return replay(append.issueId(), append.actorId(), append.key()).orElseThrow();
    }
}
