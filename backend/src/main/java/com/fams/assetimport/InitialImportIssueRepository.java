package com.fams.assetimport;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SimplePropertySqlParameterSource;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Profile("fams-product")
@Repository
class InitialImportIssueRepository {
    record Search(String batchId, Integer sheetRow, String missingColumn, Long operatorId,
                  LocalDateTime firstSeenFrom, LocalDateTime firstSeenBefore, LocalDateTime oldestFirstSeen,
                  boolean overdue, LocalDateTime now, long offset, int limit) {}

    record Row(long id, String batchId, int sheetRow, long operatorId, String operatorName,
               LocalDateTime firstSeenAt, LocalDateTime dueAt, String errorsJson,
               long version, String reason, LocalDate nextDate, LocalDateTime nextDueAt) {}

    record CalendarRow(long id, LocalDateTime firstSeenAt, String calendarSnapshotJson) {}
    record Deadline(long id, LocalDateTime dueAt) {}

    record FollowUp(long issueId, long version, long recordedBy, String reason, LocalDate nextDate,
                    LocalDateTime nextDueAt, LocalDateTime recordedAt) {}

    private static final String MATCHES = """
            FROM fams_initial_import_issue i
            JOIN fams_asset_import_batch b ON b.id=i.batch_id
            JOIN fams_system_account a ON a.id=b.actor_account_id
            JOIN fams_employee e ON e.id=a.employee_id
            JOIN fams_asset_import_row r ON r.batch_id=i.batch_id AND r.sheet_row=i.sheet_row AND r.row_status='ERROR'
            LEFT JOIN fams_initial_import_follow_up f ON f.issue_id=i.id AND f.version=(
                SELECT MAX(previous.version) FROM fams_initial_import_follow_up previous WHERE previous.issue_id=i.id)
            WHERE i.active_guard=1
              AND (:batchId IS NULL OR i.batch_id=:batchId)
              AND (:sheetRow IS NULL OR i.sheet_row=:sheetRow)
              AND (:operatorId IS NULL OR b.actor_account_id=:operatorId)
              AND (:firstSeenFrom IS NULL OR i.first_seen_at>=:firstSeenFrom)
              AND (:firstSeenBefore IS NULL OR i.first_seen_at<:firstSeenBefore)
              AND (:oldestFirstSeen IS NULL OR i.first_seen_at<=:oldestFirstSeen)
              AND (NOT :overdue OR COALESCE(f.next_due_at,i.due_at)<=:now)
              AND (:missingColumn IS NULL OR EXISTS (
                  SELECT 1 FROM JSON_TABLE(r.errors_json, '$[*]' COLUMNS (
                      column_name VARCHAR(512) PATH '$.column',
                      reason_code VARCHAR(96) PATH '$.reason'
                  )) error_cell WHERE error_cell.column_name=:missingColumn AND error_cell.reason_code='REQUIRED'))
            """;

    private final JdbcClient db;
    private final NamedParameterJdbcTemplate writes;

    InitialImportIssueRepository(JdbcClient db, NamedParameterJdbcTemplate writes) {
        this.db = db;
        this.writes = writes;
    }

    List<Row> find(Search search) {
        return db.sql("""
                SELECT i.id,i.batch_id,i.sheet_row,b.actor_account_id operator_id,e.name operator_name,
                       i.first_seen_at,i.due_at,r.errors_json,COALESCE(f.version,0) version,
                       f.reason,f.next_date,f.next_due_at
                """ + MATCHES + " ORDER BY i.first_seen_at,i.id LIMIT :limit OFFSET :offset")
                .paramSource(search).query(new DataClassRowMapper<>(Row.class)).list();
    }

    long count(Search search) {
        return db.sql("SELECT COUNT(*) " + MATCHES).paramSource(search).query(Long.class).single();
    }

    Optional<String> lockOpenIssue(long id) {
        return db.sql("""
                SELECT calendar_snapshot_json FROM fams_initial_import_issue
                WHERE id=:id AND active_guard=1 FOR UPDATE
                """).param("id", id).query(String.class).optional();
    }

    long currentVersion(long id) {
        return db.sql("""
                SELECT COALESCE(MAX(version),0) FROM fams_initial_import_follow_up WHERE issue_id=:id
                """).param("id", id).query(Long.class).single();
    }

    void addFollowUp(FollowUp followUp) {
        db.sql("""
                INSERT INTO fams_initial_import_follow_up
                  (issue_id,version,recorded_by,reason,next_date,next_due_at,recorded_at)
                VALUES (:issueId,:version,:recordedBy,:reason,:nextDate,:nextDueAt,:recordedAt)
                """).paramSource(followUp).update();
    }

    List<CalendarRow> findOpenIssuesWithoutDeadline() {
        return db.sql("""
                SELECT id,first_seen_at,calendar_snapshot_json FROM fams_initial_import_issue
                WHERE active_guard=1 AND due_at IS NULL ORDER BY id LIMIT 250
                """).query(new DataClassRowMapper<>(CalendarRow.class)).list();
    }

    void setDeadlines(List<Deadline> deadlines) {
        writes.batchUpdate("""
                UPDATE fams_initial_import_issue SET due_at=:dueAt
                WHERE id=:id AND active_guard=1 AND due_at IS NULL
                """, deadlines.stream().map(SimplePropertySqlParameterSource::new).toArray(SqlParameterSource[]::new));
    }
}
