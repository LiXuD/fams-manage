package com.fams.assetimport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;

@EnabledIfSystemProperty(named = "d6.08.initial.issue.upgrade.runtime", matches = "true")
class InitialImportIssueUpgradeRuntimeCase {
    @Test
    void v88CarriesForwardTheSurvivingPreviewWithoutRewritingImportData() {
        var source = new DriverManagerDataSource(System.getenv("D6_08_INITIAL_ISSUE_DATASOURCE_URL"),
                System.getenv("D6_08_INITIAL_ISSUE_DATASOURCE_USERNAME"),
                System.getenv("D6_08_INITIAL_ISSUE_DATASOURCE_PASSWORD"));
        var db = new JdbcTemplate(source);
        var before = Flyway.configure().dataSource(source).locations("classpath:db/migration/d6_04").target("87").load();
        before.migrate();
        seedUpgradeFixture(db);
        var oldRows = db.queryForList("SELECT * FROM fams_asset_import_row ORDER BY sheet_row");
        String batchSql = """
                SELECT id,batch_status,preview_version,total_rows,ready_rows,error_rows,HEX(source_xlsx) source,
                    source_sha256,created_at,updated_at FROM fams_asset_import_batch
                """;
        var oldBatches = db.queryForList(batchSql);
        var after = Flyway.configure().dataSource(source).locations("classpath:db/migration/d6_04").target("88").load();
        assertEquals(1, after.migrate().migrationsExecuted);
        assertEquals(0, after.migrate().migrationsExecuted);
        assertEquals(oldRows, db.queryForList("SELECT * FROM fams_asset_import_row ORDER BY sheet_row"));
        assertEquals(oldBatches, db.queryForList(batchSql));

        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_initial_import_issue", Long.class));
        var issue = db.queryForMap("SELECT * FROM fams_initial_import_issue WHERE sheet_row=3");
        var firstSeen = Instant.parse("2026-11-09T01:00:00Z");
        assertEquals(LocalDateTime.ofInstant(firstSeen, ZoneOffset.UTC), issue.get("first_seen_at"));
        assertNull(issue.get("due_at"));
        var calendar = InitialImportCalendar.read(new ObjectMapper(), issue.get("calendar_snapshot_json").toString());
        assertEquals(Instant.parse("2026-11-17T16:00:00Z"), calendar.dueAt(firstSeen));
        assertThrows(DuplicateKeyException.class, () -> db.update("""
                INSERT INTO fams_initial_import_issue (batch_id,sheet_row,first_seen_at,calendar_snapshot_json)
                VALUES (?,3,'2026-11-09 01:00:00','{}')
                """, issue.get("batch_id")));

        Flyway.configure().dataSource(source).locations("classpath:db/migration/d6_04").target("89").load().migrate();
        db.update("""
                INSERT INTO fams_initial_import_follow_up
                    (issue_id,version,recorded_by,reason,next_date,next_due_at,recorded_at)
                VALUES (?,1,1,'Recheck the original label','2026-11-25','2026-11-24 16:00:00','2026-11-19 01:00:00')
                """, issue.get("id"));
        var priorFollowUp = db.queryForList("SELECT * FROM fams_initial_import_follow_up");
        var evidenceUpgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration/d6_04")
                .target("90").load();
        assertEquals(1, evidenceUpgrade.migrate().migrationsExecuted);
        assertEquals(0, evidenceUpgrade.migrate().migrationsExecuted);
        assertEquals(oldBatches, db.queryForList(batchSql));
        assertEquals(oldRows, db.queryForList("SELECT * FROM fams_asset_import_row ORDER BY sheet_row"));
        assertEquals(issue, db.queryForMap("SELECT * FROM fams_initial_import_issue WHERE sheet_row=3"));
        assertEquals(priorFollowUp, db.queryForList("SELECT * FROM fams_initial_import_follow_up"));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_initial_import_issue_evidence", Long.class));
        String appendEvidence = """
                INSERT INTO fams_initial_import_issue_evidence
                    (issue_id,recorded_by,request_key,field_name,detail,recorded_at)
                VALUES (?,1,'legacy-evidence-key','Category','Label checked','2026-11-21 03:00:00')
                """;
        assertEquals(1, db.update(appendEvidence, issue.get("id")));
        assertThrows(DuplicateKeyException.class, () -> db.update(appendEvidence, issue.get("id")));

        var dailyModeUpgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration/d6_04")
                .target("91").load();
        assertEquals(1, dailyModeUpgrade.migrate().migrationsExecuted);
        assertEquals(0, dailyModeUpgrade.migrate().migrationsExecuted);
        assertEquals("INITIAL", db.queryForObject("SELECT import_mode FROM fams_asset_import_batch", String.class));
        assertEquals(oldBatches, db.queryForList(batchSql));
        assertEquals(oldRows, db.queryForList("SELECT * FROM fams_asset_import_row ORDER BY sheet_row"));
        assertEquals(1L, db.queryForObject("SELECT COUNT(*) FROM fams_initial_import_issue_evidence", Long.class));

        String insertEvent = """
                INSERT INTO fams_asset_import_event (batch_id,actor_account_id,action,detail_json,occurred_at)
                VALUES (?,1,?,'{}','2026-11-21 03:00:00')
                """;
        Object batchId = issue.get("batch_id");
        assertEquals(1, db.update(insertEvent, batchId, "ASSET_IMPORT_PREVIEWED"));
        var oldEvents = db.queryForList("SELECT * FROM fams_asset_import_event ORDER BY id");
        var confirmedEventUpgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration/d6_04")
                .target("92").load();
        assertEquals(1, confirmedEventUpgrade.migrate().migrationsExecuted);
        assertEquals(0, confirmedEventUpgrade.migrate().migrationsExecuted);
        assertEquals(oldEvents, db.queryForList("SELECT * FROM fams_asset_import_event ORDER BY id"));
        assertEquals(1, db.update(insertEvent, batchId, "ASSET_IMPORT_DAILY_CONFIRMED"));
        assertEquals(oldBatches, db.queryForList(batchSql));

        String marker = "INSERT INTO fams_message_receipt (account_id,message_kind,message_id,read_at)"
                + " VALUES (1,?,42,'2026-11-21 04:00:00')";
        db.update(marker, "TODO");
        db.update(marker, "REMINDER");
        String oldMarkers = "SELECT * FROM fams_message_receipt WHERE message_kind IN ('TODO','REMINDER')"
                + " ORDER BY message_kind";
        var previous = db.queryForList(oldMarkers);
        var resultUpgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration/d6_04")
                .target("93").load();
        assertEquals(1, resultUpgrade.migrate().migrationsExecuted);
        assertEquals(0, resultUpgrade.migrate().migrationsExecuted);
        assertEquals(1, db.update(marker, "RESULT"));
        assertThrows(DuplicateKeyException.class, () -> db.update(marker, "RESULT"));
        var invalid = assertThrows(org.springframework.jdbc.UncategorizedSQLException.class,
                () -> db.update(marker, "UNKNOWN"));
        assertEquals(3819, invalid.getSQLException().getErrorCode());
        assertEquals(previous, db.queryForList(oldMarkers));
    }

    private void seedUpgradeFixture(JdbcTemplate db) {
        db.update("""
                INSERT INTO fams_organization (id,code,code_normalized,name,status,created_at,updated_at)
                VALUES (1,'ROOT','ROOT','Root','ACTIVE',NOW(3),NOW(3))
                """);
        db.update("""
                INSERT INTO fams_employee
                    (id,employee_no,employee_no_normalized,name,organization_id,status,created_at,updated_at)
                VALUES (1,'E1','E1','Operator',1,'ACTIVE',NOW(3),NOW(3))
                """);
        db.update("""
                INSERT INTO fams_system_account (id,employee_id,username,username_normalized,password_hash,status,
                    initial_password_required,created_at,updated_at)
                VALUES (1,1,'operator','OPERATOR','unused','ENABLED',FALSE,NOW(3),NOW(3))
                """);
        db.update("""
                INSERT INTO fams_business_parameter_version
                    (id,version,status,effective_at,actor_account_id,actor_username,snapshot_json,created_at)
                VALUES (1,1,'SUPERSEDED','2026-11-01',1,'operator',
                    '{"timezone":"Asia/Shanghai","workWeek":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],
                      "holidays":["2026-11-10"]}','2026-11-01'),
                    (2,2,'ACTIVE','2026-11-13',1,'operator','{"timezone":"UTC"}','2026-11-13')
                """);
        String batch = "00000000-0000-4000-8000-000000000088";
        db.update("""
                INSERT INTO fams_asset_import_batch (id,actor_account_id,upload_key,source_sha256,source_bytes,
                    source_xlsx,batch_status,preview_version,total_rows,ready_rows,error_rows,created_at,updated_at)
                VALUES (?,1,'legacy-preview-key',REPEAT('a',64),1,X'01','PREVIEWED',2,2,1,1,'2026-11-01','2026-11-14')
                """, batch);
        db.update("""
                INSERT INTO fams_asset_import_row (batch_id,sheet_row,source_json,resolved_json,errors_json,row_status)
                VALUES (?,2,'{}','{}',NULL,'READY'),
                    (?,3,'{}',NULL,'[{"column":"Category","reason":"REQUIRED"}]','ERROR')
                """, batch, batch);
        db.update("""
                INSERT INTO fams_asset_import_event (batch_id,actor_account_id,action,detail_json,occurred_at)
                VALUES (?,1,'ASSET_IMPORT_PREVIEWED','{"version":1}','2026-11-04 01:00:00'),
                    (?,1,'ASSET_IMPORT_PREVIEWED','{"version":2}','2026-11-09 01:00:00')
                """, batch, batch);
    }
}
