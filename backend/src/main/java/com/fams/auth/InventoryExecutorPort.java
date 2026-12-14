package com.fams.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Read-only port answering which accounts may act as inventory executors: an enabled account
 * without an initial-password obligation, an active employee and organization, and at least one
 * of the executor roles (employee, department asset manager, asset admin, warehouse operator).
 */
@Component
@Profile("fams-product")
public final class InventoryExecutorPort {

    /**
     * Eligible executor option. Component names mirror the choices() SQL aliases (already
     * camelCase CAST-as-CHAR strings) because the row list is returned verbatim as the
     * /inventory/executors HTTP body; the serialized shape is frozen by SmallPortsWireShapeTest.
     */
    public record ExecutorChoice(String id, String name, String organizationId) {}

    private static final DataClassRowMapper<ExecutorChoice> CHOICE = new DataClassRowMapper<>(ExecutorChoice.class);

    private static final String ELIGIBLE =
            " FROM fams_system_account a JOIN fams_employee e ON e.id=a.employee_id JOIN"
                + " fams_organization o ON o.id=e.organization_id WHERE a.status='ENABLED' AND"
                + " a.initial_password_required=FALSE AND e.status='ACTIVE' AND o.status='ACTIVE'"
                + " AND EXISTS (SELECT 1 FROM fams_account_role r WHERE r.account_id=a.id AND"
                + " r.role_code IN"
                + " ('EMPLOYEE','DEPARTMENT_ASSET_MANAGER','ASSET_ADMIN','WAREHOUSE_OPERATOR'))";
    private final JdbcTemplate db;

    /**
     * Wires the port to the account, employee and organization tables.
     *
     * @param db JDBC template used for the eligibility queries
     */
    public InventoryExecutorPort(JdbcTemplate db) {
        this.db = db;
    }

    /**
     * Checks executor eligibility of one account, holding a shared lock on the account row so a
     * concurrent status change cannot slip in after the check.
     *
     * @param accountId account to check
     * @return true when the account satisfies every executor eligibility condition
     */
    public boolean eligible(long accountId) {
        return !db.queryForList("SELECT a.id" + ELIGIBLE + " AND a.id=? FOR SHARE", Long.class, accountId)
                .isEmpty();
    }

    /**
     * Paged list of eligible executor options ordered by account id, returned verbatim as the
     * executors HTTP body.
     *
     * @param page 1-based page number
     * @param size page size
     * @return the executor choices for the requested page
     */
    public List<ExecutorChoice> choices(int page, int size) {
        return db.query(
                        "SELECT CAST(a.id AS CHAR) AS id,e.name,CAST(e.organization_id AS CHAR) AS"
                            + " organizationId"
                            + ELIGIBLE
                            + " ORDER BY a.id LIMIT ? OFFSET ?",
                        CHOICE, size, (page - 1) * size);
    }
}
