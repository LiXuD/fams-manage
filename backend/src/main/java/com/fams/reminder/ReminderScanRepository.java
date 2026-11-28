package com.fams.reminder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Fixed projections for scheduled notification scans. */
@Repository
@Profile("fams-product")
class ReminderScanRepository {
    interface Candidate {
        long id();
    }

    record InboundDue(long id, String receiptStatus, String timezoneSnapshot, LocalDateTime submittedAt,
            LocalDateTime adminDecisionDueAt, LocalDateTime warehouseClaimDueAt,
            LocalDateTime warehouseFirstExecutionDueAt, String snapshotJson) implements Candidate {}
    record ReceiptDue(long id, LocalDateTime receiptDeadlineAt, Long employeeId, String snapshotJson) implements Candidate {}
    record InventoryDue(long id, LocalDateTime dueAt, String timezoneId) implements Candidate {}
    record FactoryDue(long id, LocalDate expectedReturnDate, String timezoneId, Long processorAccountId)
            implements Candidate {}
    record LoanDue(long id, LocalDate expectedReturnDate, String parameterSnapshotJson, long assigneeAccountId)
            implements Candidate {}
    record LossDue(long id, LocalDate nextReviewDate, Long processorAccountId, String scheduleEvent) implements Candidate {}
    record DispositionDue(long id, LocalDate dueDate, LocalDateTime dueAt, String dueTimezone, long processorAccountId)
            implements Candidate {}

    record DutyContacts(long primaryAccountId, Long backupAccountId) {}
    record EscalationNotice(long noticeId, long businessId, LocalDateTime deadlineAt,
            LocalDateTime noticeAt, String snapshotJson) {}
    record FirstExecutionClaim(String businessType, long businessId, long claimId,
            LocalDateTime acquiredAt, String parameterSnapshotJson) {}

    private static final DataClassRowMapper<DutyContacts> CONTACTS = new DataClassRowMapper<>(DutyContacts.class);
    private static final DataClassRowMapper<EscalationNotice> ESCALATION =
            new DataClassRowMapper<>(EscalationNotice.class);
    private static final DataClassRowMapper<FirstExecutionClaim> CLAIM = new DataClassRowMapper<>(FirstExecutionClaim.class);
    private static final DataClassRowMapper<InboundDue> INBOUND =
            new DataClassRowMapper<>(InboundDue.class);
    private static final DataClassRowMapper<ReceiptDue> RECEIPT =
            new DataClassRowMapper<>(ReceiptDue.class);
    private static final DataClassRowMapper<InventoryDue> INVENTORY =
            new DataClassRowMapper<>(InventoryDue.class);
    private static final DataClassRowMapper<FactoryDue> FACTORY =
            new DataClassRowMapper<>(FactoryDue.class);
    private static final DataClassRowMapper<LoanDue> LOAN =
            new DataClassRowMapper<>(LoanDue.class);
    private static final DataClassRowMapper<LossDue> LOSS =
            new DataClassRowMapper<>(LossDue.class);
    private static final DataClassRowMapper<DispositionDue> DISPOSITION =
            new DataClassRowMapper<>(DispositionDue.class);
    private static final String NEXT_PAGE = " AND x.id>? ORDER BY x.id LIMIT 200";

    // The original acquisition survives later edits. A first handover or transfer resolves the timeout.
    static final String FIRST_EXECUTION = """
            SELECT 'REQUISITION' business_type, request.id business_id, ownership.id claim_id,
                   ownership.acquired_at, request.parameter_snapshot_json
            FROM fams_requisition request JOIN fams_requisition_ownership ownership
              ON ownership.request_id=request.id AND ownership.active_guard=1 AND ownership.ownership_version=0
            WHERE request.request_status IN ('WAREHOUSE_PROCESSING','WAITING_HANDOVER')
              AND NOT EXISTS (
                  SELECT 1 FROM fams_requisition_allocation item
                  JOIN fams_requisition_handover handover ON handover.allocation_id=item.id
                  WHERE item.request_id=request.id
              )
            UNION ALL
            SELECT 'TRANSFER', request.id, todo.id, todo.opened_at,
                   (SELECT item.parameter_snapshot_json FROM fams_transfer_item item
                    WHERE item.request_id=request.id ORDER BY item.id LIMIT 1)
            FROM fams_transfer request JOIN fams_todo todo
              ON todo.business_type='TRANSFER' AND todo.business_id=request.id AND todo.todo_type='EXECUTION'
                AND todo.active_guard=1 AND todo.assignee_account_id=request.processor_account_id
            WHERE request.request_status IN ('PROCESSING','WAITING_HANDOVER') AND request.ownership_version=0
              AND NOT EXISTS (
                  SELECT 1 FROM fams_transfer_event event WHERE event.request_id=request.id
                    AND event.event_type IN ('TRANSFER_DELIVER','TRANSFER_VERIFY')
              )
            UNION ALL
            SELECT 'ASSET_RETURN', returned.id, todo.id, todo.opened_at, returned.parameter_snapshot_json
            FROM fams_asset_return returned JOIN fams_todo todo
              ON todo.business_type='ASSET_RETURN' AND todo.business_id=returned.id AND todo.todo_type='INSPECTION'
                AND todo.pool_type='WAREHOUSE_OPERATOR' AND todo.active_guard=1
                AND todo.assignee_account_id=returned.processor_account_id
            WHERE returned.return_status='WAREHOUSE_PROCESSING' AND returned.ownership_version=0
              AND returned.inspection_result IS NULL
              AND EXISTS (
                  SELECT 1 FROM fams_asset_business_lock held
                  WHERE held.business_type='ASSET_RETURN' AND held.business_id=returned.id
                    AND held.business_item_id=returned.id AND held.asset_id=returned.asset_id
                    AND held.released_at IS NULL
              )
            UNION ALL
            SELECT 'REPAIR', repair.id, repair.id, repair.claimed_at,
                CASE
                  WHEN repair.first_execution_parameter_snapshot_json IS NOT NULL
                    THEN repair.first_execution_parameter_snapshot_json
                  WHEN origin.repair_id IS NOT NULL THEN source_return.parameter_snapshot_json
                  WHEN version.effective_at < repair.created_at
                    AND JSON_UNQUOTE(JSON_EXTRACT(version.snapshot_json,'$.timezone'))=repair.timezone_id
                    AND EXISTS (SELECT 1 FROM fams_repair_event event
                                WHERE event.repair_id=repair.id AND event.action='REPAIR_SUBMITTED')
                    THEN version.snapshot_json
                END
            FROM fams_repair_request repair
            LEFT JOIN fams_repair_return_origin origin ON origin.repair_id=repair.id
            LEFT JOIN fams_return_followup followup ON followup.id=origin.followup_id
            LEFT JOIN fams_asset_return source_return ON source_return.id=followup.return_id
                AND source_return.asset_id=repair.asset_id AND followup.asset_id=repair.asset_id
            LEFT JOIN fams_business_parameter_version version ON repair.first_execution_parameter_snapshot_json IS NULL
                AND origin.repair_id IS NULL AND version.id=(
                    SELECT last_parameters.id FROM fams_business_parameter_version last_parameters
                    WHERE last_parameters.effective_at <= repair.created_at
                    ORDER BY last_parameters.effective_at DESC, last_parameters.version DESC LIMIT 1
                )
            WHERE repair.repair_status='WAREHOUSE_PROCESSING' AND repair.ownership_version=1
                AND repair.claimed_at IS NOT NULL AND repair.accepted_at IS NULL
                AND repair.processor_account_id IS NOT NULL
                AND EXISTS (
                    SELECT 1 FROM fams_asset_business_lock held
                    WHERE held.business_type='REPAIR' AND held.business_id=repair.id
                        AND held.asset_id=repair.asset_id AND held.released_at IS NULL
                )
            """;

    private final JdbcTemplate db;

    ReminderScanRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<InboundDue> inbound(long after) {
        return db.query("""
                SELECT x.id,x.receipt_status,x.timezone_snapshot,x.submitted_at,x.admin_decision_due_at,
                       x.warehouse_claim_due_at,x.warehouse_first_execution_due_at,v.snapshot_json
                FROM fams_inbound_receipt x
                JOIN fams_business_parameter_version v ON v.id=x.parameter_version_id
                WHERE x.receipt_status IN ('PENDING_ADMIN_DECISION','WAITING_WAREHOUSE_CLAIM','WAREHOUSE_PROCESSING')
                  AND (x.receipt_status<>'WAREHOUSE_PROCESSING' OR
                """ + InboundReminderState.FIRST_ACCEPTANCE_PENDING + ")" + NEXT_PAGE, INBOUND, after);
    }

    List<ReceiptDue> receipts(long after) {
        return db.query("""
                SELECT x.id,h.receipt_deadline_at,
                       COALESCE(x.receipt_target_employee_id,d.target_employee_id,
                                d.target_department_employee_id) AS employee_id,
                       q.parameter_snapshot_json AS snapshot_json
                FROM fams_requisition_allocation x
                JOIN fams_requisition_demand d ON d.id=x.demand_id
                JOIN fams_requisition_handover h ON h.allocation_id=x.id
                JOIN fams_requisition q ON q.id=x.request_id
                WHERE x.allocation_status='DELIVERED_WAITING_RECEIPT' AND q.request_status='WAITING_HANDOVER'
                """ + NEXT_PAGE, RECEIPT, after);
    }

    List<ReceiptDue> transfers(long after) {
        return db.query("""
                SELECT x.id,x.receipt_deadline_at,x.receiver_employee_id AS employee_id,
                       x.parameter_snapshot_json AS snapshot_json
                FROM fams_transfer_item x WHERE x.item_status='DELIVERED'
                """ + NEXT_PAGE, RECEIPT, after);
    }

    List<InventoryDue> inventory(long after) {
        return db.query("""
                SELECT x.id,x.due_at,x.timezone_id FROM fams_inventory_task x WHERE x.task_status='IN_PROGRESS'
                """ + NEXT_PAGE, INVENTORY, after);
    }

    List<FactoryDue> factoryReturns(long after) {
        return db.query("""
             SELECT x.id,x.expected_return_date,p.timezone_id,p.processor_account_id
               FROM fams_repair_factory_round x JOIN fams_repair_request p ON p.id=x.repair_id
              WHERE x.round_status='DISPATCHED' AND EXISTS (
                    SELECT 1 FROM fams_todo t
                    WHERE t.business_type='REPAIR' AND t.business_id=x.repair_id AND t.todo_type='FACTORY_RETURN'
                        AND t.todo_status='OPEN' AND t.closed_at IS NULL AND t.opened_at>=x.dispatched_at
              )""" + NEXT_PAGE, FACTORY, after);
    }

    List<LoanDue> overdueLoans(long after) {
        return db.query("""
             SELECT x.id,x.expected_return_date,x.parameter_snapshot_json,t.assignee_account_id
               FROM fams_loan x JOIN fams_asset asset ON asset.id=x.asset_id
               JOIN fams_todo t ON t.business_type='LOAN' AND t.business_id=x.id
                    AND t.todo_type='OVERDUE' AND t.todo_status='OPEN' AND t.pool_type='EMPLOYEE'
              WHERE x.relation_status='OPEN' AND asset.lifecycle_status<>'SCRAPPED'
                    AND asset.exception_status<>'LOST' AND t.assignee_account_id IS NOT NULL
                """ + NEXT_PAGE, LOAN, after);
    }

    List<LossDue> lossReviews(long after) {
        return db.query("""
             SELECT x.id,x.next_review_date,x.processor_account_id,(
                 SELECT e.detail_json FROM fams_loss_event e WHERE e.report_id=x.id
                    AND e.action IN ('LOSS_SEARCH_STARTED','LOSS_CONFIRMED','LOSS_FOLLOWED_UP','LOSS_INITIAL_OPENED')
                 ORDER BY e.id DESC LIMIT 1
             ) AS schedule_event FROM fams_loss_report x JOIN fams_asset asset ON asset.id=x.asset_id
              WHERE x.report_status IN ('SEARCHING','CONFIRMED_LOST') AND x.next_review_date IS NOT NULL
                AND asset.lifecycle_status<>'SCRAPPED'
                AND NOT EXISTS (SELECT 1 FROM fams_scrap_request s JOIN fams_scrap_disposition d ON d.request_id=s.id
                    WHERE s.source_type='LOSS' AND s.source_business_id=x.id
                      AND d.disposition_status='LOSS_WRITTEN_OFF')""" + NEXT_PAGE, LOSS, after);
    }

    List<DispositionDue> dispositions(long after) {
        return db.query("""
             SELECT x.id,d.due_date,d.due_at,d.due_timezone,d.processor_account_id FROM fams_scrap_disposition d
               JOIN fams_scrap_request x ON x.id=d.request_id
              WHERE d.disposition_status='PENDING_DISPOSITION' AND x.request_status='EXECUTED'
                """ + NEXT_PAGE, DISPOSITION, after);
    }

    DutyContacts activeDutyContacts(String roleCode) {
        return db.query("""
                SELECT primary_account_id,backup_account_id FROM fams_duty_assignment
                WHERE role_code=? AND duty_status='ACTIVE'
                """, CONTACTS, roleCode).stream().findFirst().orElse(null);
    }

    List<EscalationNotice> escalationPage(String select, long after) {
        return db.query(select + NEXT_PAGE, ESCALATION, after);
    }

    List<FirstExecutionClaim> firstExecutionClaims() {
        return db.query(FIRST_EXECUTION, CLAIM);
    }

    List<Long> inventoryExecutors(long taskId) {
        return db.queryForList("""
                SELECT DISTINCT executor_account_id FROM fams_inventory_item
                WHERE task_id=? AND executor_account_id IS NOT NULL
                """, Long.class, taskId);
    }

    String activeParameterSnapshot() {
        return db.queryForList("""
                SELECT snapshot_json FROM fams_business_parameter_version WHERE status='ACTIVE'
                ORDER BY version DESC LIMIT 1
                """, String.class).stream().findFirst().orElse(null);
    }

    Long enabledAccountForEmployee(long employeeId) {
        return db.queryForList("""
                SELECT id FROM fams_system_account WHERE employee_id=? AND status='ENABLED'
                """, Long.class, employeeId).stream().findFirst().orElse(null);
    }
}
