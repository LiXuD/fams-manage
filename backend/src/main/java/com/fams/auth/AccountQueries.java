package com.fams.auth;

import org.springframework.jdbc.core.JdbcTemplate;

/** Reuse the caller's connection. Employee status alone does not grant warehouse authority. */
public final class AccountQueries {
    private AccountQueries() { }

    public static boolean lockEligibleOperator(JdbcTemplate db, long accountId, Long employeeId) {
        return !db.queryForList("""
                SELECT e.id FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=? WHERE e.id=? AND e.status='ACTIVE'
                AND o.status='ACTIVE' AND r.role_code='WAREHOUSE_OPERATOR' FOR UPDATE
                """, Long.class, accountId, employeeId).isEmpty();
    }

    public static Long enabledAccountForEmployee(JdbcTemplate db, long employeeId) {
        return db.queryForList("""
                SELECT id FROM fams_system_account WHERE employee_id=? AND status='ENABLED'
                """, Long.class, employeeId).stream().findFirst().orElse(null);
    }
}
