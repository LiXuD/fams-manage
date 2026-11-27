package com.fams.loan;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Repository
@Profile("fams-product")
class LoanRepository {
    private static final String LOAN_COLUMNS = """
            l.id,l.asset_id,l.borrower_employee_id,l.using_organization_id,l.source_type,l.source_request_id,
            l.source_allocation_id,l.initial_batch_id,l.initial_sheet_row,l.borrowed_date,l.original_return_date,
            l.expected_return_date,l.parameter_snapshot_json,l.relation_status,l.closed_at,l.version,l.created_at,
            l.updated_at,l.open_asset_id
            """;
    private static final String LOAN_SCOPE =
            "(? OR l.borrower_employee_id=? OR (? AND l.using_organization_id=?))";
    private static final String ASSET_COLUMNS =
            "a.asset_code,a.name,a.lifecycle_status,a.exception_status,a.version AS current_asset_version";
    private static final String EXTENSIONS = """
            SELECT id,loan_id,request_id,target_version,original_due_date,requested_due_date,reason,proposed_by,
                   extension_status,decided_by,decision_reason,decided_business_date,overdue_from,overdue_through,
                   created_at,decided_at,version
            FROM fams_loan_extension
            """;

    private static final String OPEN_BORROWING = """
            SELECT id,version,borrower_employee_id,using_organization_id,expected_return_date
            FROM fams_loan WHERE asset_id=? AND relation_status='OPEN'
            """;

    private static final DataClassRowMapper<OpenBorrowingRow> OPEN = new DataClassRowMapper<>(OpenBorrowingRow.class);
    private static final DataClassRowMapper<InitialBorrowingRow> INITIAL = new DataClassRowMapper<>(InitialBorrowingRow.class);

    private static final DataClassRowMapper<LoanRow> LOAN = new DataClassRowMapper<>(LoanRow.class);
    private static final DataClassRowMapper<AssetRow> ASSET = new DataClassRowMapper<>(AssetRow.class);
    private static final RowMapper<LoanWithAsset> LOAN_WITH_ASSET =
            (row, index) -> new LoanWithAsset(LOAN.mapRow(row, index), ASSET.mapRow(row, index));
    private static final DataClassRowMapper<ExtensionRow> EXTENSION = new DataClassRowMapper<>(ExtensionRow.class);
    private static final DataClassRowMapper<ReminderRow> REMINDER = new DataClassRowMapper<>(ReminderRow.class);
    private static final DataClassRowMapper<ReceiptRow> RECEIPT = new DataClassRowMapper<>(ReceiptRow.class);

    private final JdbcTemplate db;

    LoanRepository(JdbcTemplate db) {
        this.db = db;
    }

    long countLoans(boolean global, long employeeId, boolean departmentManager, long organizationId) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) FROM fams_loan l WHERE " + LOAN_SCOPE,
                Long.class, global, employeeId, departmentManager, organizationId), "LOAN_COUNT_MISSING");
    }

    List<LoanWithAsset> listLoans(boolean global, long employeeId, boolean departmentManager, long organizationId,
            int limit, int offset) {
        return db.query("SELECT " + LOAN_COLUMNS + "," + ASSET_COLUMNS
                        + " FROM fams_loan l JOIN fams_asset a ON a.id=l.asset_id WHERE " + LOAN_SCOPE
                        + " ORDER BY l.id DESC LIMIT ? OFFSET ?",
                LOAN_WITH_ASSET, global, employeeId, departmentManager, organizationId, limit, offset);
    }

    LoanRow lockLoan(long id) {
        return findLockedLoan(id).orElseThrow(() -> new LoanFailure("LOAN_NOT_FOUND", 404));
    }

    Optional<LoanRow> findLockedLoan(long id) {
        return db.query("SELECT " + LOAN_COLUMNS + " FROM fams_loan l WHERE l.id=? FOR UPDATE", LOAN, id)
                .stream().findFirst();
    }

    AssetRow lockReminderAsset(long id) {
        return db.queryForObject("SELECT " + ASSET_COLUMNS + " FROM fams_asset a WHERE a.id=? FOR UPDATE", ASSET, id);
    }

    AssetRow asset(long id) {
        return db.query("SELECT " + ASSET_COLUMNS + " FROM fams_asset a WHERE a.id=?", ASSET, id)
                .stream().findFirst().orElseThrow(() -> new LoanFailure("LOAN_NOT_FOUND", 404));
    }

    List<ExtensionRow> listExtensions(boolean administrator, long proposer, int limit, int offset) {
        return db.query(EXTENSIONS + "WHERE (? OR proposed_by=?) ORDER BY id DESC LIMIT ? OFFSET ?",
                EXTENSION, administrator, proposer, limit, offset);
    }

    long countExtensions(boolean administrator, long proposer) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_loan_extension WHERE (? OR proposed_by=?)",
                Long.class, administrator, proposer), "LOAN_COUNT_MISSING");
    }

    ExtensionRow extension(long id, boolean lock) {
        return db.query(EXTENSIONS + "WHERE id=?" + (lock ? " FOR UPDATE" : ""), EXTENSION, id)
                .stream().findFirst().orElseThrow(() -> new LoanFailure("LOAN_NOT_FOUND", 404));
    }

    List<ExtensionRow> extensions(long id) {
        return db.query(EXTENSIONS + "WHERE loan_id=? ORDER BY id", EXTENSION, id);
    }

    List<ReminderRow> reminders(long loanId) {
        return db.query("""
                SELECT id,loan_id,expected_return_date,reminder_business_date,reminder_type,overdue_from,created_at
                FROM fams_loan_reminder WHERE loan_id=? ORDER BY id
                """, REMINDER, loanId);
    }

    ReceiptRow lockReceipt(long account, String operation, String key) {
        return db.query("""
                SELECT id,payload_sha256,response_body_json
                FROM fams_idempotency_record WHERE actor_account_id=? AND operation_id=?
                  AND idempotency_key=? FOR UPDATE
                """, RECEIPT, account, operation, key).stream().findFirst().orElse(null);
    }

    List<OpenBorrowingRow> lockOpenBorrowing(long assetId) {
        return db.query(OPEN_BORROWING + "FOR UPDATE", OPEN, assetId);
    }

    List<OpenBorrowingRow> lockOpenBorrowing(long assetId, long borrower, long organization) {
        return db.query(OPEN_BORROWING + "AND borrower_employee_id=? AND using_organization_id=? FOR UPDATE",
                OPEN, assetId, borrower, organization);
    }

    List<InitialBorrowingRow> lockInitialBorrowing(long assetId) {
        return db.query("""
                SELECT source_type,initial_batch_id,relation_status,version
                FROM fams_loan WHERE asset_id=? FOR UPDATE
                """, INITIAL, assetId);
    }

    record OpenBorrowingRow(long id, long version, long borrowerEmployeeId, long usingOrganizationId,
            LocalDate expectedReturnDate) {}

    record InitialBorrowingRow(String sourceType, String initialBatchId, String relationStatus, long version) {}

    record LoanRow(long id, long assetId, long borrowerEmployeeId, long usingOrganizationId, String sourceType,
            Long sourceRequestId, Long sourceAllocationId, String initialBatchId, Long initialSheetRow,
            LocalDate borrowedDate, LocalDate originalReturnDate, LocalDate expectedReturnDate,
            String parameterSnapshotJson, String relationStatus, LocalDateTime closedAt, long version,
            LocalDateTime createdAt, LocalDateTime updatedAt, Long openAssetId) {}

    record AssetRow(String assetCode, String name, String lifecycleStatus, String exceptionStatus,
            long currentAssetVersion) {}

    record LoanWithAsset(LoanRow loan, AssetRow asset) {}

    record ExtensionRow(long id, Long loanId, Long requestId, long targetVersion, LocalDate originalDueDate,
            LocalDate requestedDueDate, String reason, long proposedBy, String extensionStatus, Long decidedBy,
            String decisionReason, LocalDate decidedBusinessDate, LocalDate overdueFrom, LocalDate overdueThrough,
            LocalDateTime createdAt, LocalDateTime decidedAt, long version) {}

    record ReminderRow(long id, long loanId, LocalDate expectedReturnDate, LocalDate reminderBusinessDate,
            String reminderType, LocalDate overdueFrom, LocalDateTime createdAt) {}

    record ReceiptRow(long id, String payloadSha256, String responseBodyJson) {}
}
