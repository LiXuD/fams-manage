package com.fams.repair;

import com.fams.repair.RepairReadRows.ConflictEvent;
import com.fams.repair.RepairReadRows.Decision;
import com.fams.repair.RepairReadRows.Event;
import com.fams.repair.RepairReadRows.Handover;
import com.fams.repair.RepairReadRows.Header;
import com.fams.repair.RepairReadRows.Inbound;
import com.fams.repair.RepairReadRows.OperatorCandidate;
import com.fams.repair.RepairReadRows.PhysicalHandling;
import com.fams.repair.RepairReadRows.ProcessorAccount;
import com.fams.repair.RepairReadRows.Receipt;
import com.fams.repair.RepairReadRows.Recollection;
import com.fams.repair.RepairReadRows.ReturnOrigin;
import com.fams.repair.RepairReadRows.Target;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Profile("fams-product")
@Repository
class RepairReadRepository {
    private static final String VISIBLE =
                " FROM fams_repair_request WHERE (? OR creator_account_id=? OR"
                    + " responsible_employee_id=? OR shared_responsible_employee_id=? OR (? AND"
                    + " using_organization_id=?) OR (? AND approval_snapshot_json IS NOT NULL) OR"
                    + " EXISTS(SELECT 1 FROM fams_repair_approved_return_target t WHERE"
                    + " t.repair_id=fams_repair_request.id AND t.receiver_account_id=? AND"
                    + " t.employee_id=? AND t.organization_id=? AND (t.custody_type='PERSONAL' OR"
                    + " ?) AND t.id=(SELECT MAX(t2.id) FROM fams_repair_approved_return_target t2"
                    + " WHERE t2.repair_id=t.repair_id)))";
    private static final String HEADER_COLUMNS = """
            SELECT
            id, asset_id, creator_account_id, version, asset_version, repair_status, fault, impact, occurred_at,
            allowed_method, processor_account_id, ownership_version, claimed_at, accepted_at, completed_at,
            source_snapshot_json, responsible_employee_id, shared_responsible_employee_id, using_organization_id,
            approval_snapshot_json, loan_snapshot_json, timezone_id, created_at
            """;
    private static final String RETURN_HANDOVERS = """
            SELECT
                id, repair_id, round_number, handover_status, active_repair_id, target_snapshot_json,
                before_asset_version, delivered_at, delivery_evidence, delivered_by, recorded_at, receipt_at,
                receipt_evidence, received_by
            FROM fams_repair_return_handover
            """;
    private static final String APPROVED_TARGETS = """
            SELECT
            id, repair_id, proposal_id, target_json, receiver_account_id, employee_id, organization_id,
            custody_type, approved_by, approved_at
            FROM fams_repair_approved_return_target
            WHERE repair_id=?
            ORDER BY id DESC
            """;
    private static final String ACTIVE_LOCK = """
            SELECT lock_version FROM fams_asset_business_lock
            WHERE asset_id=? AND business_type='REPAIR' AND business_id=? AND released_at IS NULL
            """;
    private static final DataClassRowMapper<Receipt> RECEIPT =
            new DataClassRowMapper<>(Receipt.class);
    private static final DataClassRowMapper<ConflictEvent> CONFLICT_EVENT =
            new DataClassRowMapper<>(ConflictEvent.class);
    private static final DataClassRowMapper<OperatorCandidate> OPERATOR_CANDIDATE =
            new DataClassRowMapper<>(OperatorCandidate.class);
    private static final DataClassRowMapper<ProcessorAccount> PROCESSOR_ACCOUNT =
            new DataClassRowMapper<>(ProcessorAccount.class);
    private static final DataClassRowMapper<Header> HEADER =
            new DataClassRowMapper<>(Header.class);
    private static final DataClassRowMapper<Decision> DECISION =
            new DataClassRowMapper<>(Decision.class);
    private static final DataClassRowMapper<Event> EVENT =
            new DataClassRowMapper<>(Event.class);
    private static final DataClassRowMapper<PhysicalHandling> PHYSICAL_HANDLING =
            new DataClassRowMapper<>(PhysicalHandling.class);
    private static final DataClassRowMapper<Inbound> INBOUND =
            new DataClassRowMapper<>(Inbound.class);
    private static final DataClassRowMapper<Handover> HANDOVER =
            new DataClassRowMapper<>(Handover.class);
    private static final DataClassRowMapper<Target> TARGET =
            new DataClassRowMapper<>(Target.class);
    private static final DataClassRowMapper<Recollection> RECOLLECTION =
            new DataClassRowMapper<>(Recollection.class);
    private static final DataClassRowMapper<ReturnOrigin> RETURN_ORIGIN =
            new DataClassRowMapper<>(ReturnOrigin.class);

    record Visibility(boolean administrator, long accountId, long employeeId, long organizationId,
            boolean departmentManager, boolean warehouse) {
        Object[] parameters(Object... suffix) {
            Object[] scope = {administrator, accountId, employeeId, employeeId, departmentManager, organizationId,
                    warehouse, accountId, employeeId, organizationId, departmentManager};
            Object[] args = Arrays.copyOf(scope, scope.length + suffix.length);
            System.arraycopy(suffix, 0, args, scope.length, suffix.length);
            return args;
        }
    }

    private final JdbcTemplate db;

    RepairReadRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<Header> list(Visibility scope, int size, long offset) {
        return db.query(HEADER_COLUMNS + VISIBLE + " ORDER BY id DESC LIMIT ? OFFSET ?", HEADER,
                scope.parameters(size, offset));
    }

    long count(Visibility scope) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + VISIBLE, Long.class, scope.parameters()));
    }

    Header lockedHeader(long id) {
        return db.query(HEADER_COLUMNS + " FROM fams_repair_request WHERE id=? FOR UPDATE", HEADER, id)
                .stream().findFirst().orElseThrow(() -> new RepairFailure(404, "REPAIR_NOT_FOUND"));
    }

    List<String> inventoryEvidence(long id) {
        return db.queryForList("SELECT source_context_json FROM fams_repair_inventory_evidence"
                + " WHERE repair_id=? ORDER BY observation_id", String.class, id);
    }

    Long activeLock(long assetId, long repairId) {
        return db.queryForList(ACTIVE_LOCK, Long.class, assetId, repairId).stream().findFirst().orElse(null);
    }

    Long requiredActiveLock(long assetId, long repairId) {
        return db.queryForObject(ACTIVE_LOCK, Long.class, assetId, repairId);
    }

    List<Long> lockedActiveVersions(long assetId, long repairId) {
        return db.queryForList(ACTIVE_LOCK + " FOR UPDATE", Long.class, assetId, repairId);
    }

    Receipt lockedReceipt(long actorId, String operation, UUID key) {
        return db.query("""
                SELECT repair_id, payload_sha256, response_json
                FROM fams_repair_receipt
                WHERE actor_account_id=? AND operation=? AND request_id=? FOR UPDATE
                """, RECEIPT, actorId, operation, key.toString()).stream().findFirst().orElse(null);
    }

    ConflictEvent latestEventForShare(long repairId) {
        return db.query("""
                SELECT actor_username, occurred_at
                FROM fams_repair_event
                WHERE repair_id=? AND action<>'REPAIR_CONFLICT_REJECTED'
                ORDER BY id DESC LIMIT 1 FOR SHARE
                """, CONFLICT_EVENT, repairId).stream().findFirst().orElse(null);
    }

    List<OperatorCandidate> operatorCandidates(long excludedAccountId) {
        return db.query("""
                SELECT a.id, e.name
                FROM fams_system_account a JOIN fams_employee e ON e.id=a.employee_id
                JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=a.id
                WHERE a.status='ENABLED' AND a.initial_password_required=FALSE AND e.status='ACTIVE'
                    AND o.status='ACTIVE' AND r.role_code='WAREHOUSE_OPERATOR' AND a.id<>?
                ORDER BY a.id
                """, OPERATOR_CANDIDATE, excludedAccountId);
    }

    ProcessorAccount lockedProcessorAccount(long accountId) {
        return db.query("""
                SELECT employee_id, status, initial_password_required
                FROM fams_system_account WHERE id=? FOR UPDATE
                """, PROCESSOR_ACCOUNT, accountId).stream().findFirst().orElse(null);
    }

    boolean lockedProcessorEligibility(long accountId, Long employeeId) {
        return !db.queryForList("""
                SELECT e.id FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                JOIN fams_account_role r ON r.account_id=?
                WHERE e.id=? AND e.status='ACTIVE' AND o.status='ACTIVE'
                    AND r.role_code='WAREHOUSE_OPERATOR' FOR UPDATE
                """, Long.class, accountId, employeeId).isEmpty();
    }

    ReturnOrigin returnOrigin(long id) {
        return db.query("""
                SELECT followup_id, source_context_json
                FROM fams_repair_return_origin
                WHERE repair_id=?
                """, RETURN_ORIGIN, id).stream().findFirst().orElse(null);
    }

    Handover lockedOutstandingReturn(long id) {
        return db.query(RETURN_HANDOVERS + """
                WHERE repair_id=? AND handover_status IN ('WAITING_RECEIPT','REFUSED')
                FOR UPDATE
                """, HANDOVER, id).stream().findFirst().orElse(null);
    }

    Handover lockedReturnHandover(long repairId, long handoverId) {
        return db.query(RETURN_HANDOVERS + " WHERE repair_id=? AND id=? FOR UPDATE",
                        HANDOVER, repairId, handoverId).stream().findFirst()
                .orElseThrow(() -> new RepairFailure(404, "REPAIR_RETURN_NOT_FOUND"));
    }

    long historyTotal(long id) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_repair_event WHERE repair_id=?", Long.class, id));
    }

    Target latestApprovedTarget(long id) {
        return db.query(APPROVED_TARGETS + " LIMIT 1", TARGET, id).stream().findFirst().orElse(null);
    }

    List<Target> approvedTargets(long id) {
        return db.query(APPROVED_TARGETS + " LIMIT 100", TARGET, id);
    }

    String latestLossReportId(long id) {
        var reports = db.queryForList("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(detail_json,'$.reportId'))
                FROM fams_repair_event
                WHERE repair_id=? AND action='REPAIR_LOSS_HANDED_OFF'
                ORDER BY id DESC LIMIT 1
                """, String.class, id);
        return reports.isEmpty() ? null : reports.getFirst();
    }

    List<Decision> decisions(long id) {
        return db.query("""
                SELECT
                    id, repair_id, before_version, after_version, result, allowed_method, snapshot_json, reason,
                    actor_account_id, recorded_at
                FROM fams_repair_decision
                WHERE repair_id=? ORDER BY id DESC LIMIT 100
                """, DECISION, id);
    }

    List<Event> events(long id) {
        return db.query("""
                SELECT
                    id, repair_id, action, before_version, after_version, actor_account_id, actor_username, actor_role,
                    detail_json, occurred_at
                FROM fams_repair_event
                WHERE repair_id=? ORDER BY id DESC LIMIT 100
                """, EVENT, id);
    }

    List<PhysicalHandling> physicalHandlings(long id) {
        return db.query("""
                SELECT
                    repair_id, handler_employee_id, actual_location_id, location_version,
                    before_asset_version, occurred_at, evidence, actor_account_id, recorded_at
                FROM fams_repair_physical_handling
                WHERE repair_id=?
                """, PHYSICAL_HANDLING, id);
    }

    List<Inbound> inbounds(long id) {
        return db.query("""
                SELECT
                    repair_id, warehouse_id, location_id, warehouse_version, location_version, before_asset_version,
                    occurred_at, evidence, actor_account_id, recorded_at
                FROM fams_repair_inbound
                WHERE repair_id=?
                """, INBOUND, id);
    }

    List<Handover> returnHandovers(long id) {
        return db.query(RETURN_HANDOVERS + " WHERE repair_id=? ORDER BY id DESC LIMIT 100", HANDOVER, id);
    }

    List<Recollection> recollections(long id) {
        return db.query("""
                SELECT
                    r.handover_id, r.handler_employee_id, r.actual_location_id, r.location_version, r.occurred_at,
                    r.evidence, r.actor_account_id, r.recorded_at
                FROM fams_repair_return_recollection r JOIN fams_repair_return_handover h ON h.id=r.handover_id
                WHERE h.repair_id=? ORDER BY h.id DESC LIMIT 100
                """, RECOLLECTION, id);
    }
}
