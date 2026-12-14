package com.fams.loan;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;

/** Return owns the completed inspection, followup obligation and atomic lock adoption. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class LoanReturnRepairPort {
    private static final Logger LOG = LoggerFactory.getLogger(LoanReturnRepairPort.class);

    public record Context(
            long id,
            long version,
            long returnId,
            long assetId,
            Long loanId,
            long processorAccountId,
            long warehouseId,
            long locationId,
            Instant inspectedAt,
            String reason,
            String parametersJson,
            long lockVersion) {}

    private final JdbcTemplate db;
    private final AssetReturnRepository repository;
    private final Clock clock;

    LoanReturnRepairPort(JdbcTemplate db, AssetReturnRepository repository, Clock clock) {
        this.db = db;
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * Pending return-sourced repair followups for the repair domain. The page and row shapes are
     * the frozen pre-refactor wire projection (JAVA-08); see LoanViews.RepairFollowupSource.
     */
    public LoanViews.Page<LoanViews.RepairFollowupSource> list(int page, int size) {
        LOG.debug("Listing RETURN_REPAIR followup pages page={} size={}", page, size);
        var rows = repository.repairFollowups(size, ((long) page - 1) * size);
        return new LoanViews.Page<>(rows.stream().map(LoanViews::repairFollowupSource).toList(),
                repository.countRepairFollowups(), page, size);
    }

    public Context pending(long id) {
        LOG.debug("Locking pending RETURN_REPAIR followup FOR UPDATE id={}", id);
        var row = repository.lockRepairSource(id);
        if (row == null || !"REPAIR".equals(row.businessType()) || !"PENDING".equals(row.followupStatus())
                || row.linkedRepairId() != null || !"COMPLETED".equals(row.returnStatus())
                || !"DAMAGED".equals(row.inspectionResult())) {
            throw changed();
        }
        Long loan = row.loanId();
        if (loan != null && !Objects.equals(1L, db.queryForObject(
                "SELECT COUNT(*) FROM fams_loan WHERE id=? AND asset_id=? AND relation_status='RETURNED'",
                Long.class, loan, row.assetId()))) {
            throw changed();
        }
        var locks = repository.lockRepairSourceVersions(row.assetId(), id);
        if (locks.size() != 1) {
            throw changed();
        }
        return new Context(id, row.version(), row.returnId(), row.assetId(), loan, row.processorAccountId(),
                row.warehouseId(), row.locationId(), row.completedAt().toInstant(ZoneOffset.UTC), row.reason(),
                row.parameterSnapshotJson(), locks.getFirst());
    }

    public void adopt(Context source, long repair) {
        if (db.update(
                        "UPDATE fams_return_followup SET"
                            + " followup_status='ACCEPTED',linked_repair_id=?,"
                            + "last_repair_id=?,repair_status='PENDING_ADMIN_DECISION',version=version+1"
                            + " WHERE id=? AND version=? AND followup_status='PENDING' AND"
                            + " linked_repair_id IS NULL",
                        repair,
                        repair,
                        source.id(),
                        source.version())
                != 1) {
            throw changed();
        }
        if (db.update(
                        "UPDATE fams_asset_business_lock SET"
                            + " business_type='REPAIR',business_id=?,business_item_id=?,lock_version=lock_version+1"
                            + " WHERE asset_id=? AND business_type='RETURN_REPAIR' AND"
                            + " business_id=? AND business_item_id=? AND released_at IS NULL AND"
                            + " lock_version=?",
                        repair,
                        repair,
                        source.assetId(),
                        source.id(),
                        source.id(),
                        source.lockVersion())
                != 1) {
            throw changed();
        }
        closeTodos(source.id());
        LOG.debug("Adopted followup id={} into repair={} and moved the business lock", source.id(), repair);
    }

    public void progress(long followup, long repair, String status, Long processor) {
        LOG.debug("Progressing RETURN_REPAIR followup={} repair={} status={}", followup, repair, status);
        Long assetId = repository.lockLinkedRepairAsset(followup, repair);
        if (assetId == null) {
            throw changed();
        }
        if (processor != null) {
            db.update(
                    "UPDATE fams_return_followup SET processor_account_id=? WHERE id=?",
                    processor,
                    followup);
        }
        boolean retry = "REJECTED".equals(status) || "CANCELLED".equals(status);
        if (retry) {
            if (db.update(
                    "UPDATE fams_asset_business_lock SET"
                        + " business_type='RETURN_REPAIR',business_id=?,business_item_id=?,lock_version=lock_version+1"
                        + " WHERE asset_id=? AND business_type='REPAIR' AND business_id=?"
                        + " AND released_at IS NULL",
                    followup,
                    followup,
                    assetId,
                    repair)
                    != 1) {
                throw changed();
            }
        }
        db.update(
                "UPDATE fams_return_followup SET followup_status=?,repair_status=?,"
                        + "linked_repair_id=?,version=version+1 WHERE id=?",
                retry ? "PENDING" : "COMPLETED".equals(status) ? "CLOSED" : "ACCEPTED",
                status,
                retry ? null : repair,
                followup);
        if (retry) {
            closeTodos(followup);
            db.update(
                    "INSERT INTO"
                        + " fams_todo(pool_type,business_type,business_id,todo_type,todo_status,opened_at)"
                        + " VALUES ('ASSET_ADMIN','RETURN_REPAIR',?,'FOLLOWUP','OPEN',?)",
                    followup,
                    clock.instant());
        }
    }

    private void closeTodos(long id) {
        db.update(
                "UPDATE fams_todo SET todo_status='CLOSED',closed_at=? WHERE"
                        + " business_type='RETURN_REPAIR' AND business_id=? AND closed_at IS NULL",
                clock.instant(),
                id);
    }

    private LoanRepairPort.Failure changed() {
        return new LoanRepairPort.Failure("REPAIR_RETURN_SOURCE_CHANGED");
    }
}
