package com.fams.loss;

import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Fixed-column reads for loss reports, recoveries, events and receipts. */
@Repository
@Profile("fams-product")
class LossReadRepository {
    private static final String COLUMNS = """
            SELECT r.id, r.asset_id, r.creator_account_id, r.version, r.asset_version,
                   r.report_status, r.last_seen_at, r.last_location, r.circumstances,
                   r.processor_account_id, r.ownership_version, r.recovered_at, r.confirmed_lost_at,
                   r.last_follow_up_at, r.next_review_date, r.source_snapshot_json, r.recovery_snapshot_json,
                   r.responsible_employee_id, r.shared_responsible_employee_id, r.using_organization_id,
                   r.approval_snapshot_json, r.confirmation_snapshot_json
            """;
    private static final String SCOPE = """
            (? OR r.creator_account_id=? OR r.responsible_employee_id=?
               OR r.shared_responsible_employee_id=? OR (? AND r.using_organization_id=?)
            """;
    private static final String REPORTS = " FROM fams_loss_report r WHERE " + SCOPE
            + " OR (? AND r.approval_snapshot_json IS NOT NULL))";
    private static final String FOLLOW_UPS = """
             FROM fams_loss_report r JOIN fams_asset a ON a.id=r.asset_id
             WHERE r.report_status='CONFIRMED_LOST' AND a.exception_status='LOST'
               AND a.lifecycle_status NOT IN ('SCRAPPED','PENDING_SCRAP') AND
            """ + SCOPE + " OR ?)";
    private static final String RECOVERY_COLUMNS = """
            SELECT id, version, asset_version, recovery_status, creator_account_id, processor_account_id,
                   ownership_version, request_snapshot_json, approval_snapshot_json, execution_snapshot_json
            FROM fams_loss_recovery
            """;
    private static final DataClassRowMapper<Recovery> RECOVERY = new DataClassRowMapper<>(Recovery.class);
    private static final DataClassRowMapper<Event> EVENT = new DataClassRowMapper<>(Event.class);
    private static final DataClassRowMapper<Receipt> RECEIPT = new DataClassRowMapper<>(Receipt.class);
    private static final DataClassRowMapper<BusinessLock> BUSINESS_LOCK = new DataClassRowMapper<>(BusinessLock.class);
    private static final String ACTIVE_REPORT_LOCK = """
            FROM fams_asset_business_lock WHERE asset_id=? AND business_type='LOST_REPORT'
                AND business_id=? AND released_at IS NULL
            """;
    private static final DataClassRowMapper<Report> REPORT = new DataClassRowMapper<>(Report.class);

    private final JdbcTemplate db;

    LossReadRepository(JdbcTemplate db) {
        this.db = db;
    }

    ReportPage reports(Current current, int page, int size) {
        return page(REPORTS, " ORDER BY r.id DESC LIMIT ? OFFSET ?", current, page, size);
    }

    ReportPage followUps(Current current, int page, int size) {
        return page(FOLLOW_UPS, " ORDER BY r.next_review_date,r.id LIMIT ? OFFSET ?", current, page, size);
    }

    private ReportPage page(String filter, String order, Current current, int page, int size) {
        Object[] scope = {
            current.has(Role.ASSET_ADMIN), current.id(), current.employeeId(), current.employeeId(),
            current.has(Role.DEPARTMENT_ASSET_MANAGER), current.organizationId(), current.has(Role.WAREHOUSE_OPERATOR)
        };
        var parameters = Arrays.copyOf(scope, scope.length + 2);
        parameters[scope.length] = size;
        parameters[scope.length + 1] = ((long) page - 1) * size;
        var rows = db.query(COLUMNS + filter + order, REPORT, parameters);
        long total = Objects.requireNonNull(db.queryForObject("SELECT COUNT(*)" + filter, Long.class, scope));
        return new ReportPage(rows, total);
    }

    Report lockedReport(long id) {
        return db.query(COLUMNS + " FROM fams_loss_report r WHERE r.id=? FOR UPDATE", REPORT, id)
                .stream().findFirst().orElseThrow(() -> new LossFailure(404, "LOSS_NOT_FOUND"));
    }

    long recoveryReportId(long recoveryId) {
        return db.queryForList("SELECT report_id FROM fams_loss_recovery WHERE id=?", Long.class, recoveryId)
                .stream().findFirst().orElseThrow(() -> new LossFailure(404, "LOSS_RECOVERY_NOT_FOUND"));
    }

    Recovery lockedRecovery(long id) {
        return db.query(RECOVERY_COLUMNS + " WHERE id=? FOR UPDATE", RECOVERY, id)
                .stream().findFirst().orElseThrow(() -> new LossFailure(404, "LOSS_RECOVERY_NOT_FOUND"));
    }

    List<Recovery> recoveries(long reportId) {
        return db.query(RECOVERY_COLUMNS
                + " WHERE report_id=? ORDER BY (active_guard IS NOT NULL) DESC,id DESC LIMIT 20", RECOVERY, reportId);
    }

    long recoveriesTotal(long reportId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_loss_recovery WHERE report_id=?", Long.class, reportId));
    }

    List<Event> history(long reportId) {
        return db.query("""
                SELECT id, report_id, action, before_version, after_version, actor_account_id, actor_username,
                       actor_role, detail_json, occurred_at
                FROM fams_loss_event WHERE report_id=? ORDER BY id DESC LIMIT 100
                """, EVENT, reportId);
    }

    long historyTotal(long reportId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_loss_event WHERE report_id=?", Long.class, reportId));
    }

    Long activeLockVersion(long assetId, long reportId) {
        return db.queryForList("SELECT lock_version " + ACTIVE_REPORT_LOCK, Long.class, assetId, reportId)
                .stream().findFirst().orElse(null);
    }

    List<BusinessLock> lockedBusinessLocks(long assetId, long reportId) {
        return db.query("SELECT business_item_id,lock_version " + ACTIVE_REPORT_LOCK + " FOR UPDATE",
                BUSINESS_LOCK, assetId, reportId);
    }

    boolean hasLockedAssetBusinessLock(long assetId) {
        return !db.queryForList("SELECT id FROM fams_asset_business_lock WHERE asset_id=?"
                + " AND released_at IS NULL FOR UPDATE", Long.class, assetId).isEmpty();
    }

    Receipt lockedReceipt(long accountId, String operation, UUID key) {
        return db.query("""
                SELECT report_id, payload_sha256, response_json FROM fams_loss_receipt
                WHERE actor_account_id=? AND operation=? AND request_id=? FOR UPDATE
                """, RECEIPT, accountId, operation, key.toString()).stream().findFirst().orElse(null);
    }

    record ReportPage(List<Report> rows, long total) {}

    record Report(
            long id, long assetId, long creatorAccountId, long version, long assetVersion, String reportStatus,
            LocalDateTime lastSeenAt, String lastLocation, String circumstances, Long processorAccountId,
            long ownershipVersion, LocalDateTime recoveredAt, LocalDateTime confirmedLostAt,
            LocalDateTime lastFollowUpAt, LocalDate nextReviewDate, String sourceSnapshotJson,
            String recoverySnapshotJson, Long responsibleEmployeeId, Long sharedResponsibleEmployeeId,
            Long usingOrganizationId, String approvalSnapshotJson, String confirmationSnapshotJson) {}

    record Recovery(
            long id, long version, long assetVersion, String recoveryStatus, long creatorAccountId,
            Long processorAccountId, long ownershipVersion, String requestSnapshotJson,
            String approvalSnapshotJson, String executionSnapshotJson) {}

    record Event(
            long id, long reportId, String action, long beforeVersion, long afterVersion, long actorAccountId,
            String actorUsername, String actorRole, String detailJson, LocalDateTime occurredAt) {}

    record BusinessLock(Long businessItemId, long lockVersion) {}

    record Receipt(long reportId, String payloadSha256, String responseJson) {}
}
