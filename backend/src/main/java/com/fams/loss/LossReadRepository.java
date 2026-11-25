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

/** Fixed-column report list reads and their matching counts. */
@Repository
@Profile("fams-product")
class LossReadRepository {
    private static final String COLUMNS = """
            SELECT r.id, r.asset_id, r.creator_account_id, r.version, r.asset_version,
                   r.report_status, r.last_seen_at, r.last_location, r.circumstances,
                   r.processor_account_id, r.ownership_version, r.recovered_at, r.confirmed_lost_at,
                   r.last_follow_up_at, r.next_review_date, r.source_snapshot_json, r.recovery_snapshot_json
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

    record ReportPage(List<Report> rows, long total) {}

    record Report(
            String id, String assetId, String creatorAccountId, long version, long assetVersion, String reportStatus,
            LocalDateTime lastSeenAt, String lastLocation, String circumstances, String processorAccountId,
            long ownershipVersion, LocalDateTime recoveredAt, LocalDateTime confirmedLostAt,
            LocalDateTime lastFollowUpAt, LocalDate nextReviewDate, String sourceSnapshotJson,
            String recoverySnapshotJson) {}
}
