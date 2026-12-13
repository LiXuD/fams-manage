package com.fams.transfer;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Derive one administrator task per former custodian without moving custody or releasing locks. */
@Component
@Profile("fams-product")
public class PersonnelHandoverScheduler {
    private static final String NEEDS_HANDOVER = """
            SELECT DISTINCT e.id FROM fams_asset a
            JOIN fams_employee e ON e.id=a.department_responsible_employee_id
            JOIN fams_organization o ON o.id=e.organization_id
            WHERE a.card_stage='ACTIVE' AND a.custody_type='SHARED'
              AND (e.status<>'ACTIVE' OR o.status<>'ACTIVE' OR NOT (e.organization_id <=> a.using_organization_id)
                   OR NOT EXISTS (
                       SELECT 1 FROM fams_system_account s JOIN fams_account_role r ON r.account_id=s.id
                       WHERE s.employee_id=e.id AND s.status='ENABLED' AND r.role_code='DEPARTMENT_ASSET_MANAGER'))
            """;

    private final JdbcTemplate db;

    public PersonnelHandoverScheduler(JdbcTemplate db) {
        this.db = db;
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void refresh() {
        db.update("""
                UPDATE fams_todo t LEFT JOIN (
                """ + NEEDS_HANDOVER + """
                ) pending ON pending.id=t.business_id
                SET t.todo_status='CLOSED',t.closed_at=UTC_TIMESTAMP(3)
                WHERE t.business_type='PERSONNEL_HANDOVER' AND t.todo_type='SHARED_CUSTODY_TRANSFER'
                  AND t.active_guard=1 AND pending.id IS NULL
                """);
        db.update("""
                INSERT INTO fams_todo (pool_type,business_type,business_id,todo_type,todo_status,opened_at)
                SELECT 'ASSET_ADMIN','PERSONNEL_HANDOVER',pending.id,'SHARED_CUSTODY_TRANSFER','OPEN',UTC_TIMESTAMP(3)
                FROM (
                """ + NEEDS_HANDOVER + """
                ) pending
                ON DUPLICATE KEY UPDATE id=fams_todo.id
                """);
    }
}
