package com.fams.masterdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfSystemProperty(named = "d6.p25.settings.upgrade.runtime", matches = "true")
class NotificationChannelConfigUpgradeRuntimeCase {
    private static final long AUDIT_ID = 986085;
    private static final long CHANNEL_ID = 986086;

    @Test
    void upgradesPopulatedV85AndRepeatingPreservesChannelAndAuditRows() {
        String url = System.getenv("D6_24C_TEST_DATASOURCE_URL");
        assertTrue(url != null && url.matches(
                "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/(fams-d6-24c-db-[0-9a-f]{16}|fams_duty)\\?.*"));
        var source = new DriverManagerDataSource(url,
                System.getenv("D6_24C_TEST_DATASOURCE_USERNAME"), System.getenv("D6_24C_TEST_DATASOURCE_PASSWORD"));
        var migration = Flyway.configure().dataSource(source).locations("classpath:db/migration/d6_04");
        migration.target("85").load().migrate();
        var db = new JdbcTemplate(source);
        db.update("""
                INSERT INTO fams_security_event (id,event_type,request_id,occurred_at,detail_json)
                VALUES (?,'UPGRADE_FIXTURE','00000000-0000-4000-8000-000000986085',UTC_TIMESTAMP(3),
                    JSON_OBJECT('preserve',true))
                """, AUDIT_ID);
        try {
            String audit = "SELECT * FROM fams_security_event WHERE id=?";
            var previousAudit = db.queryForMap(audit, AUDIT_ID);
            var v86 = migration.target("86").load();
            assertEquals(1, v86.migrate().migrationsExecuted);
            assertEquals(previousAudit, db.queryForMap(audit, AUDIT_ID));

            String state = "SELECT current_version,current_version_id FROM fams_notification_channel_state"
                    + " WHERE singleton_id=1";
            String channel = "SELECT * FROM fams_notification_channel_version WHERE id=?";
            var initialState = db.queryForMap(state);
            assertEquals(0L, initialState.get("current_version"));
            assertNull(initialState.get("current_version_id"));
            assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM fams_notification_channel_version", Long.class));

            db.update("""
                    INSERT INTO fams_notification_channel_version
                        (id,version,status,sms_template,wechat_template,actor_account_id,actor_username,created_at)
                    VALUES (?,1,'ACTIVE','fixture-sms','',?,'owned-upgrade-fixture',UTC_TIMESTAMP(3))
                    """, CHANNEL_ID, AUDIT_ID);
            try {
                assertEquals(1, db.update("""
                        UPDATE fams_notification_channel_state SET current_version=1,current_version_id=?
                        WHERE singleton_id=1
                        """, CHANNEL_ID));
                var configuredState = db.queryForMap(state);
                var configuredChannel = db.queryForMap(channel, CHANNEL_ID);
                assertEquals(1L, configuredState.get("current_version"));
                assertEquals(CHANNEL_ID, configuredState.get("current_version_id"));
                assertEquals(0, v86.migrate().migrationsExecuted);
                v86.validate();
                assertEquals(configuredState, db.queryForMap(state));
                assertEquals(configuredChannel, db.queryForMap(channel, CHANNEL_ID));
                assertEquals(previousAudit, db.queryForMap(audit, AUDIT_ID));
            } finally {
                db.update("""
                        UPDATE fams_notification_channel_state SET current_version=0,current_version_id=NULL
                        WHERE singleton_id=1 AND current_version_id=?
                        """, CHANNEL_ID);
                db.update("DELETE FROM fams_notification_channel_version WHERE id=?", CHANNEL_ID);
            }
        } finally {
            db.update("DELETE FROM fams_security_event WHERE id=?", AUDIT_ID);
        }
    }
}
