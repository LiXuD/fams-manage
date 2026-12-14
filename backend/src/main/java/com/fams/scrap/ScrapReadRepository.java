package com.fams.scrap;

import com.fams.scrap.ScrapReadRows.ChoiceRow;
import com.fams.scrap.ScrapReadRows.CorrectionRow;
import com.fams.scrap.ScrapReadRows.Details;
import com.fams.scrap.ScrapReadRows.DispositionRow;
import com.fams.scrap.ScrapReadRows.RecoveryRow;
import com.fams.scrap.ScrapReadRows.RequestRow;
import com.fams.scrap.ScrapReadRows.ReversalRow;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

@Repository
@Profile("fams-product")
class ScrapReadRepository {
    private static final String REQUEST_COLUMNS = """
            SELECT r.id,r.asset_id,r.creator_account_id,r.processor_account_id,r.source_type,r.source_business_id,
                   r.source_snapshot_json,r.reason,r.observed_condition,r.proposed_disposition,r.request_status,
                   r.decision_snapshot_json,r.execution_snapshot_json,r.asset_version,r.ownership_version,r.version,
                   r.initial_batch_id,r.initial_sheet_row
            """;
    private static final String SCOPE = " FROM fams_scrap_request r JOIN fams_asset a ON a.id=r.asset_id"
            + " WHERE (? OR r.creator_account_id=?"
            + " OR (? AND EXISTS (SELECT 1 FROM fams_account_authorization aa"
            + " JOIN fams_account_data_scope ds ON ds.authorization_id=aa.id"
            + " JOIN fams_account_scope_organization os ON os.data_scope_id=ds.id"
            + " WHERE aa.account_id=? AND aa.role_code='AUDIT_READ_ONLY' AND aa.superseded_at IS NULL"
            + " AND aa.authorization_status='ACTIVE' AND ds.scope_type='SPECIFIED_ORGANIZATIONS'"
            + " AND CAST(os.organization_id AS CHAR)=COALESCE(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(r.source_snapshot_json,"
            + "'$.using_organization_id')),"
            + " 'null'),CAST(a.owning_organization_id AS CHAR))))"
            + " OR (? AND CAST(JSON_UNQUOTE(JSON_EXTRACT(r.source_snapshot_json,'$.responsible_employee_id')) AS "
            + "UNSIGNED)=?)"
            + " OR (? AND CAST(JSON_UNQUOTE(JSON_EXTRACT(r.source_snapshot_json,'$.using_organization_id')) AS "
            + "UNSIGNED)=?)"
            + " OR (? AND (JSON_UNQUOTE(JSON_EXTRACT(r.decision_snapshot_json,'$.decision.result'))='APPROVE'"
            + " OR EXISTS (SELECT 1 FROM fams_scrap_correction c WHERE c.request_id=r.id"
            + " AND (c.correction_status='WAITING_WAREHOUSE_CLAIM'"
            + " OR (c.processor_account_id=? AND c.correction_status IN ('PROCESSING','COMPLETED')))))))";
    private static final String OVERDUE = " FROM fams_scrap_disposition d"
            + " JOIN fams_scrap_request r ON r.id=d.request_id"
            + " WHERE d.disposition_status='PENDING_DISPOSITION' AND r.request_status='EXECUTED'"
            + " AND (d.due_at<=? OR (d.due_at IS NULL AND d.due_date<?)) AND (? OR d.processor_account_id=?)";
    private static final DataClassRowMapper<RequestRow> REQUEST = new DataClassRowMapper<>(RequestRow.class);
    private static final DataClassRowMapper<DispositionRow> DISPOSITION =
            new DataClassRowMapper<>(DispositionRow.class);
    private static final DataClassRowMapper<CorrectionRow> CORRECTION = new DataClassRowMapper<>(CorrectionRow.class);
    private static final DataClassRowMapper<ReversalRow> REVERSAL = new DataClassRowMapper<>(ReversalRow.class);
    private static final DataClassRowMapper<RecoveryRow> RECOVERY = new DataClassRowMapper<>(RecoveryRow.class);
    private static final DataClassRowMapper<ChoiceRow> CHOICE = new DataClassRowMapper<>(ChoiceRow.class);

    record Visibility(boolean administrator, Long creator, boolean auditor, long accountId,
            boolean employee, long employeeId, boolean departmentManager, long organizationId, boolean warehouse) {
        Object[] parameters(Object... suffix) {
            Object[] scope = {administrator, creator, auditor, accountId, employee, employeeId,
                    departmentManager, organizationId, warehouse, accountId};
            Object[] parameters = Arrays.copyOf(scope, scope.length + suffix.length);
            System.arraycopy(suffix, 0, parameters, scope.length, suffix.length);
            return parameters;
        }
    }

    private final JdbcTemplate db;

    ScrapReadRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<RequestRow> list(Visibility scope, int size, long offset) {
        return db.query(REQUEST_COLUMNS + SCOPE + " ORDER BY r.id DESC LIMIT ? OFFSET ?", REQUEST,
                scope.parameters(size, offset));
    }

    long count(Visibility scope) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + SCOPE, Long.class, scope.parameters()));
    }

    RequestRow visible(Visibility scope, long id) {
        return db.query(REQUEST_COLUMNS + SCOPE + " AND r.id=?", REQUEST, scope.parameters(id))
                .stream().findFirst().orElse(null);
    }

    List<RequestRow> overdue(Timestamp cutoff, LocalDate today, boolean administrator, long accountId,
            int size, long offset) {
        return db.query(REQUEST_COLUMNS + OVERDUE + " ORDER BY d.due_date,d.request_id LIMIT ? OFFSET ?", REQUEST,
                cutoff, today, administrator, accountId, size, offset);
    }

    long countOverdue(Timestamp cutoff, LocalDate today, boolean administrator, long accountId) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + OVERDUE,
                Long.class, cutoff, today, administrator, accountId));
    }

    String activeSettings() {
        return db.queryForObject("SELECT v.snapshot_json FROM fams_business_parameter_state s"
                + " JOIN fams_business_parameter_version v ON v.id=s.current_version_id"
                + " WHERE s.singleton_id=1 AND v.status='ACTIVE'", String.class);
    }

    List<ScrapViews.HistoryEntry> history(long id) {
        return db.query("SELECT id,action,actor_username,occurred_at"
                        + " FROM fams_scrap_event WHERE request_id=? ORDER BY id DESC LIMIT 100",
                (row, index) -> new ScrapViews.HistoryEntry(row.getLong("id"), row.getString("action"),
                        row.getString("actor_username"), row.getObject("occurred_at")), id);
    }

    Details details(RequestRow request) {
        long id = request.id();
        Long lockVersion = db.queryForList("SELECT lock_version FROM fams_asset_business_lock"
                        + " WHERE asset_id=? AND business_type='SCRAP' AND business_id=?"
                        + " AND business_item_id=? AND released_at IS NULL", Long.class,
                request.assetId(), id, id).stream().findFirst().orElse(null);
        DispositionRow disposition = db.query("""
                SELECT disposition_status, DATE_FORMAT(due_date,'%Y-%m-%d') AS due_date,
                       version, custody_snapshot_json, completion_snapshot_json, processor_account_id
                FROM fams_scrap_disposition
                WHERE request_id=?
                """, DISPOSITION, id).stream().findFirst().orElse(null);
        CorrectionRow correction = db.query("SELECT c.id,c.correction_status,c.processor_account_id,c.asset_version,"
                + "c.lock_version,c.target_location_id,c.target_location_version,c.ownership_version,c.version,"
                + "c.reason,l.name AS target_location_name"
                + " FROM fams_scrap_correction c JOIN fams_location l ON l.id=c.target_location_id"
                + " WHERE c.request_id=? AND (c.active_guard=1 OR c.correction_status='COMPLETED')"
                + " ORDER BY c.active_guard DESC,c.id DESC LIMIT 1", CORRECTION, id)
                .stream().findFirst().orElse(null);
        ReversalRow reversal = db.query("SELECT r.id,r.reversal_status,r.processor_account_id,r.asset_version,"
                + "r.target_location_id,r.target_location_version,r.ownership_version,r.version,r.reason,"
                + "l.name AS target_location_name"
                + " FROM fams_scrap_reversal r JOIN fams_location l ON l.id=r.target_location_id"
                + " WHERE r.request_id=? AND (r.active_guard=1 OR r.reversal_status='COMPLETED')"
                + " ORDER BY r.active_guard DESC,r.id DESC LIMIT 1", REVERSAL, id)
                .stream().findFirst().orElse(null);
        RecoveryRow recovery = db.query("SELECT r.id,r.recovery_status,r.processor_account_id,r.asset_version,"
                + "r.reason,DATE_FORMAT(r.found_at,'%Y-%m-%dT%H:%i:%s.%f') found_at,"
                + "r.temporary_location_id,r.temporary_location_version,t.name AS temporary_location_name,"
                + "r.temporary_custodian_employee_id,e.name AS temporary_custodian_name,"
                + "r.target_location_id,r.target_location_version,l.name AS target_location_name,"
                + "r.ownership_version,r.version"
                + " FROM fams_scrap_recovery r JOIN fams_location l ON l.id=r.target_location_id"
                + " JOIN fams_location t ON t.id=r.temporary_location_id"
                + " JOIN fams_employee e ON e.id=r.temporary_custodian_employee_id"
                + " WHERE r.request_id=? AND (r.active_guard=1 OR r.recovery_status='COMPLETED')"
                + " ORDER BY r.active_guard DESC,r.id DESC LIMIT 1", RECOVERY, id)
                .stream().findFirst().orElse(null);
        return new Details(lockVersion, disposition, correction, reversal, recovery);
    }

    boolean pendingDisposition(long id, long processorId) {
        return exists("SELECT request_id FROM fams_scrap_disposition WHERE request_id=?"
                + " AND processor_account_id=? AND disposition_status='PENDING_DISPOSITION'", id, processorId);
    }

    boolean pendingDisposition(long id) {
        return exists("SELECT request_id FROM fams_scrap_disposition WHERE request_id=?"
                + " AND disposition_status='PENDING_DISPOSITION'", id);
    }

    boolean activeCorrection(long id) {
        return exists("SELECT id FROM fams_scrap_correction WHERE request_id=? AND active_guard=1", id);
    }

    boolean activeReversal(long id) {
        return exists("SELECT id FROM fams_scrap_reversal WHERE request_id=? AND active_guard=1", id);
    }

    boolean activeOrCompletedRecovery(long id) {
        return exists("SELECT id FROM fams_scrap_recovery WHERE request_id=?"
                + " AND (active_guard=1 OR recovery_status='COMPLETED')", id);
    }

    boolean writtenOffDisposition(long id) {
        return exists("SELECT request_id FROM fams_scrap_disposition WHERE request_id=?"
                + " AND disposition_status='LOSS_WRITTEN_OFF'", id);
    }

    List<ChoiceRow> choices(String kind, int size, long offset) {
        return db.query("SELECT a.id,a.name,a.version" + catalogScope(kind) + " ORDER BY a.id LIMIT ? OFFSET ?",
                CHOICE, size, offset);
    }

    long countChoices(String kind) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + catalogScope(kind), Long.class));
    }

    private static String catalogScope(String kind) {
        return switch (kind) {
            case "location" -> " FROM fams_location a LEFT JOIN fams_warehouse p ON p.id=a.warehouse_id"
                    + " WHERE a.status='ACTIVE' AND (a.warehouse_id IS NULL OR p.status='ACTIVE')";
            case "bin" -> " FROM fams_location a JOIN fams_warehouse p ON p.id=a.warehouse_id"
                    + " WHERE a.status='ACTIVE' AND a.location_type='BIN' AND p.status='ACTIVE'";
            case "employee" -> " FROM fams_employee a JOIN fams_organization p ON p.id=a.organization_id"
                    + " WHERE a.status='ACTIVE' AND p.status='ACTIVE'";
            default -> throw new com.fams.asset.AssetHandoverPort.Failure("SCRAP_CATALOG_INVALID", 400);
        };
    }

    private boolean exists(String query, Object... parameters) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS (" + query + ")", Boolean.class, parameters));
    }
}
