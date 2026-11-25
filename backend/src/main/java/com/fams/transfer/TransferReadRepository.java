package com.fams.transfer;

import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/** Reads the fixed-column transfer lists, receipt queue and personnel handover facts. */
@Repository
@Profile("fams-product")
class TransferReadRepository {
    private static final String ELIGIBLE_SCOPE = """
            FROM fams_asset a WHERE a.card_stage='ACTIVE' AND a.exception_status='NORMAL'
                AND a.lifecycle_status IN ('IN_STOCK','IN_USE')
                AND (? OR COALESCE(a.responsible_employee_id,a.department_responsible_employee_id)=?
                         OR (? AND a.using_organization_id=?))
                AND NOT EXISTS (SELECT 1 FROM fams_asset_business_lock b
                                WHERE b.asset_id=a.id AND b.released_at IS NULL)
            """;
    private static final String LIST_SCOPE = " FROM fams_transfer WHERE (? OR creator_account_id=?)";
    private static final String PENDING_SCOPE = """
            WHERE i.receiver_employee_id=? AND i.item_status='DELIVERED' AND (? IS NULL OR i.id=?)
            """;
    private static final DataClassRowMapper<Asset> ASSET = new DataClassRowMapper<>(Asset.class);
    private static final DataClassRowMapper<Summary> SUMMARY = new DataClassRowMapper<>(Summary.class);
    private static final DataClassRowMapper<Pending> PENDING = new DataClassRowMapper<>(Pending.class);
    private static final DataClassRowMapper<Catalog> CATALOG = new DataClassRowMapper<>(Catalog.class);
    private static final DataClassRowMapper<Employee> EMPLOYEE = new DataClassRowMapper<>(Employee.class);
    private static final DataClassRowMapper<HandoverAsset> HANDOVER = new DataClassRowMapper<>(HandoverAsset.class);
    private static final DataClassRowMapper<ReceiptRef> RECEIPT_REF = new DataClassRowMapper<>(ReceiptRef.class);
    private static final DataClassRowMapper<Processing> PROCESSING = new DataClassRowMapper<>(Processing.class);
    private static final DataClassRowMapper<Loan> LOAN = new DataClassRowMapper<>(Loan.class);
    private static final DataClassRowMapper<Return> RETURN = new DataClassRowMapper<>(Return.class);
    private static final DataClassRowMapper<Requisition> REQUISITION = new DataClassRowMapper<>(Requisition.class);

    private final JdbcTemplate db;

    TransferReadRepository(JdbcTemplate db) {
        this.db = db;
    }

    Rows<Asset> eligible(Current current, int page, int size) {
        boolean global = current.globalApplicant();
        boolean department = current.has(Role.DEPARTMENT_ASSET_MANAGER);
        var rows = db.query("""
                SELECT a.id,a.asset_code,a.name,a.version,a.lifecycle_status,a.custody_type,a.owning_organization_id,
                       a.using_organization_id,a.responsible_employee_id,a.department_responsible_employee_id,
                       a.storage_warehouse_id,a.current_location_id
                """ + ELIGIBLE_SCOPE + " ORDER BY a.id LIMIT ? OFFSET ?", ASSET,
                global, current.employeeId(), department, current.organizationId(), size, (page - 1) * size);
        long total = Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) " + ELIGIBLE_SCOPE, Long.class,
                global, current.employeeId(), department, current.organizationId()));
        return new Rows<>(rows, total);
    }

    Rows<Summary> requests(Current current, int page, int size) {
        long total = Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + LIST_SCOPE, Long.class,
                current.globalApplicant(), current.id()));
        var rows = db.query("""
                SELECT id,creator_account_id,reason,request_status,version,decided_by,decision_reason,
                       approved_version,processor_account_id,created_at,updated_at,decided_at,ownership_version
                """ + LIST_SCOPE + " ORDER BY id DESC LIMIT ? OFFSET ?", SUMMARY,
                current.globalApplicant(), current.id(), size, (page - 1) * size);
        return new Rows<>(rows, total);
    }

    Rows<Pending> pending(long employee, Long itemId, int page, int size) {
        var rows = db.query("""
                SELECT i.id,i.request_id,i.item_status,i.version,i.destination,i.delivered_at,i.receipt_deadline_at,
                       a.asset_code,a.name,t.version AS request_version
                FROM fams_transfer_item i JOIN fams_transfer t ON t.id=i.request_id
                JOIN fams_asset a ON a.id=i.asset_id
                """ + PENDING_SCOPE + " ORDER BY i.id LIMIT ? OFFSET ?", PENDING,
                employee, itemId, itemId, size, ((long) page - 1) * size);
        long total = Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_transfer_item i " + PENDING_SCOPE, Long.class, employee, itemId, itemId));
        return new Rows<>(rows, total);
    }

    List<Catalog> catalog(String kind, Long organization, int page, int size) {
        String sql = switch (kind) {
            case "personnel" -> """
                    SELECT id,name,version,status,organization_id,NULL AS warehouse_id,NULL AS location_type,
                           NULL AS shared_eligible FROM fams_employee
                    """;
            case "organization", "warehouse" -> """
                    SELECT id,name,version,NULL AS status,NULL AS organization_id,NULL AS warehouse_id,
                           NULL AS location_type,NULL AS shared_eligible
                    """ + ("organization".equals(kind) ? " FROM fams_organization" : " FROM fams_warehouse")
                    + " WHERE status='ACTIVE'";
            case "location" -> """
                    SELECT id,name,version,NULL AS status,NULL AS organization_id,warehouse_id,location_type,
                           NULL AS shared_eligible FROM fams_location WHERE status='ACTIVE'
                    """;
            case "employee" -> """
                    SELECT e.id,e.name,e.version,NULL AS status,e.organization_id,NULL AS warehouse_id,
                           NULL AS location_type,EXISTS (
                               SELECT 1 FROM fams_system_account a JOIN fams_account_role r ON r.account_id=a.id
                               WHERE a.employee_id=e.id AND a.status='ENABLED'
                                   AND r.role_code='DEPARTMENT_ASSET_MANAGER'
                           ) AS shared_eligible
                    FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                    WHERE e.status='ACTIVE' AND o.status='ACTIVE' AND e.organization_id=?
                    """;
            default -> throw new TransferFailure("TRANSFER_CATALOG_NOT_FOUND", 404);
        };
        String paged = sql + " ORDER BY id LIMIT ? OFFSET ?";
        int offset = (page - 1) * size;
        return "employee".equals(kind)
                ? db.query(paged, CATALOG, organization, size, offset)
                : db.query(paged, CATALOG, size, offset);
    }

    Employee employee(long id) {
        return db.query("SELECT id,name,status,organization_id FROM fams_employee WHERE id=?", EMPLOYEE, id)
                .stream().findFirst().orElseThrow(() -> new TransferFailure("TRANSFER_NOT_FOUND", 404));
    }

    List<HandoverAsset> handoverAssets(long employee) {
        return db.query("""
                SELECT a.id,a.asset_code,a.name,a.lifecycle_status,a.exception_status,a.custody_type,a.version,
                       a.current_location_id,a.using_organization_id,b.business_type,b.business_id
                FROM fams_asset a LEFT JOIN fams_asset_business_lock b ON b.asset_id=a.id AND b.released_at IS NULL
                WHERE a.responsible_employee_id=? OR a.department_responsible_employee_id=? ORDER BY a.id
                """, HANDOVER, employee, employee);
    }

    List<ReceiptRef> receiptRefs(long employee) {
        return db.query("""
                SELECT id,request_id,item_status FROM fams_transfer_item
                WHERE receiver_employee_id=? AND item_status IN ('DELIVERED','REFUSED','RECOVERY_PENDING')
                """, RECEIPT_REF, employee);
    }

    List<Processing> processing(long employee) {
        return db.query("""
                SELECT t.id,t.request_status FROM fams_transfer t
                JOIN fams_system_account a ON a.id=t.processor_account_id
                WHERE a.employee_id=? AND t.request_status IN ('PROCESSING','WAITING_HANDOVER')
                """, PROCESSING, employee);
    }

    List<Loan> openLoans(long employee) {
        return db.query("""
                SELECT id,asset_id,expected_return_date,relation_status FROM fams_loan
                WHERE borrower_employee_id=? AND relation_status='OPEN' ORDER BY id
                """, LOAN, employee);
    }

    List<Return> openReturns(long employee) {
        return db.query("""
                SELECT r.id,r.asset_id,r.return_status FROM fams_asset_return r
                LEFT JOIN fams_system_account a ON a.id=r.processor_account_id
                WHERE (r.responsible_employee_id=? OR a.employee_id=?)
                      AND r.return_status IN ('PENDING_APPROVAL','WAITING_WAREHOUSE_CLAIM','WAREHOUSE_PROCESSING')
                ORDER BY r.id
                """, RETURN, employee, employee);
    }

    List<Requisition> openRequisitions(long employee) {
        return db.query("""
                SELECT DISTINCT r.id,r.request_no,r.request_status FROM fams_requisition r
                LEFT JOIN fams_requisition_demand d ON d.request_id=r.id
                LEFT JOIN fams_requisition_ownership o ON o.request_id=r.id AND o.archived_at IS NULL
                LEFT JOIN fams_system_account a ON a.id=o.processor_account_id
                WHERE (d.target_employee_id=? OR d.target_department_employee_id=? OR a.employee_id=?)
                    AND r.request_status IN ('PENDING_ADMIN_DECISION','WAITING_WAREHOUSE_CLAIM',
                                            'WAREHOUSE_PROCESSING','WAITING_HANDOVER')
                ORDER BY r.id
                """, REQUISITION, employee, employee, employee);
    }

    record Rows<T>(List<T> items, long total) {}

    record Asset(
            long id, String assetCode, String name, long version, String lifecycleStatus, String custodyType,
            Long owningOrganizationId, Long usingOrganizationId, Long responsibleEmployeeId,
            Long departmentResponsibleEmployeeId, Long storageWarehouseId, Long currentLocationId) {}

    record Summary(
            long id, long creatorAccountId, String reason, String requestStatus, long version, Long decidedBy,
            String decisionReason, Long approvedVersion, Long processorAccountId, LocalDateTime createdAt,
            LocalDateTime updatedAt, LocalDateTime decidedAt, long ownershipVersion) {}

    record Pending(
            long id, long requestId, String itemStatus, long version, String destination, LocalDateTime deliveredAt,
            LocalDateTime receiptDeadlineAt, String assetCode, String name, long requestVersion) {}

    record Catalog(
            long id, String name, long version, String status, Long organizationId, Long warehouseId,
            String locationType, Long sharedEligible) {}

    record Employee(long id, String name, String status, Long organizationId) {}

    record HandoverAsset(
            long id, String assetCode, String name, String lifecycleStatus, String exceptionStatus, String custodyType,
            long version, Long currentLocationId, Long usingOrganizationId, String businessType, Long businessId) {}

    record ReceiptRef(long id, long requestId, String itemStatus) {}

    record Processing(long id, String requestStatus) {}

    // Preserve the driver's DATE representation in the existing response.
    record Loan(long id, long assetId, Object expectedReturnDate, String relationStatus) {}

    record Return(long id, long assetId, String returnStatus) {}

    record Requisition(long id, String requestNo, String requestStatus) {}
}
