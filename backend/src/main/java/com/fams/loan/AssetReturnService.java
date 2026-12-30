package com.fams.loan;

import com.fams.asset.AssetHandoverPort;
import com.fams.asset.AssetReturnPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.business.ReturnLossOpeningPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;

@Service
@Profile("fams-product")
class AssetReturnService {
    private static final Logger LOG = LoggerFactory.getLogger(AssetReturnService.class);

    private final JdbcTemplate db;
    private final AssetReturnRepository repository;
    private final ObjectMapper json;
    private final Clock clock;
    private final RequisitionActorContext actors;
    private final AssetReturnPort assets;
    private final AssetHandoverPort handover;
    private final LoanReminderService reminders;
    private final ObjectProvider<ReturnLossOpeningPort> lossReports;

    AssetReturnService(JdbcTemplate db, AssetReturnRepository repository, ObjectMapper json, Clock clock,
            RequisitionActorContext actors,
            AssetReturnPort assets, AssetHandoverPort handover, LoanReminderService reminders,
            ObjectProvider<ReturnLossOpeningPort> lossReports) {
        this.db = db;
        this.repository = repository;
        this.json = json;
        this.clock = clock;
        this.actors = actors;
        this.assets = assets;
        this.handover = handover;
        this.reminders = reminders;
        this.lossReports = lossReports;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanViews.Page<LoanViews.AssetReturn> list(Actor actor, int page, int size) {
        LOG.debug("Listing asset returns actor={} page={} size={}", actor.id(), page, size);
        var current = actors.revalidateLocked(actor);
        boolean departmentManager = current.has(Role.DEPARTMENT_ASSET_MANAGER);
        var items = repository.list(current.globalApplicant(), current.employeeId(), departmentManager,
                current.organizationId(), size, (page - 1) * size);
        long total = repository.count(current.globalApplicant(), current.employeeId(), departmentManager,
                current.organizationId());
        var returnIds = items.stream().filter(item -> "TRANSFERRED".equals(item.returnStatus()))
                .map(AssetReturnRepository.ReturnRow::id).toList();
        var summaries = new java.util.HashMap<Long, ReturnLossOpeningPort.Summary>();
        if (!returnIds.isEmpty()) {
            var followups = repository.lossLinks(returnIds);
            var progress = lossReports.getObject().latest(followups.stream()
                    .map(AssetReturnRepository.FollowupLink::id).toList());
            for (var followup : followups) {
                summaries.put(followup.returnId(), progress.get(followup.id()));
            }
        }
        var recoveryIds = summaries.values().stream()
                .filter(java.util.Objects::nonNull).map(ReturnLossOpeningPort.Summary::recoveryReturnId)
                .filter(java.util.Objects::nonNull).map(Long::valueOf).distinct().toList();
        var statuses = repository.recoveryStatuses(recoveryIds).stream().collect(java.util.stream.Collectors.toMap(
                AssetReturnRepository.RecoveryStatus::returnId, AssetReturnRepository.RecoveryStatus::status));
        var results = items.stream().map(item -> {
            var summary = summaries.get(item.id());
            String recoveryId = summary == null ? null : summary.recoveryReturnId();
            return LoanViews.assetReturn(json, item, summary, recoveryId == null ? null : statuses.get(recoveryId));
        }).toList();
        return new LoanViews.Page<>(results, total, page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanViews.ReturnCatalogPage catalog(Actor actor, String kind, int page, int size) {
        LOG.debug("Reading asset return catalog actor={} kind={} page={} size={}", actor.id(), kind, page, size);
        var current = actors.revalidateLocked(actor);
        role(current, Role.WAREHOUSE_OPERATOR);
        return new LoanViews.ReturnCatalogPage(repository.catalog(kind, size, (page - 1) * size), page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanViews.Page<LoanViews.ReturnAssetChoice> eligible(Actor actor, Long assetId, int page, int size) {
        LOG.debug("Listing eligible return assets actor={} page={} size={}", actor.id(), page, size);
        var current = actors.revalidateLocked(actor);
        boolean administrator = current.has(Role.ASSET_ADMIN);
        boolean departmentManager = current.has(Role.DEPARTMENT_ASSET_MANAGER);
        var rows = repository.eligible(administrator, current.employeeId(), departmentManager,
                current.organizationId(), assetId, size, ((long) page - 1) * size);
        long total = repository.countEligible(administrator, current.employeeId(), departmentManager,
                current.organizationId(), assetId);
        return new LoanViews.Page<>(rows, total, page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanViews.AssetReturnDetail get(Actor actor, long id) {
        LOG.debug("Reading asset return detail actor={} returnId={}", actor.id(), id);
        var current = actors.revalidateLocked(actor);
        var row = repository.lockReturn(id);
        visible(current, row);
        var asset = repository.asset(row.assetId());
        Long lockVersion = repository.returnLockVersion(row.assetId(), id);
        boolean canReportMissing = lockVersion != null && "WAREHOUSE_PROCESSING".equals(row.returnStatus())
                && current.has(Role.WAREHOUSE_OPERATOR)
                && java.util.Objects.equals(current.id(), row.processorAccountId());
        var followups = repository.followups(id).stream().map(followup -> followupView(current, followup)).toList();
        return LoanViews.assetReturnDetail(LoanViews.assetReturn(json, row, null), asset,
                lockVersion, canReportMissing, followups);
    }

    private LoanViews.Followup followupView(Current current, AssetReturnRepository.FollowupRow row) {
        if (!"LOST_REPORT".equals(row.businessType())) {
            return LoanViews.repairFollowup(row);
        }
        long id = row.id();
        var report = lossReports.getObject().latest(id);
        String recoveryReturnStatus = null;
        if (report != null && report.recoveryReturnId() != null) {
            var acceptance = db.queryForList("SELECT return_status FROM fams_asset_return WHERE id=?",
                    String.class, Long.parseLong(report.recoveryReturnId()));
            if (!acceptance.isEmpty()) {
                recoveryReturnStatus = acceptance.getFirst();
            }
        }
        Long missingLossLockVersion = null;
        Boolean canRetryMissingLoss = null;
        if ("PENDING".equals(row.followupStatus()) && current.has(Role.WAREHOUSE_OPERATOR)
                && current.id() == row.processorAccountId()) {
            var lockVersions = db.queryForList("SELECT lock_version FROM fams_asset_business_lock"
                    + " WHERE business_type='RETURN_LOST_REPORT' AND business_id=? AND released_at IS NULL",
                    Long.class, id);
            if (!lockVersions.isEmpty()) {
                missingLossLockVersion = lockVersions.getFirst();
                canRetryMissingLoss = true;
            }
        }
        return LoanViews.lostReportFollowup(row, report, recoveryReturnStatus, missingLossLockVersion,
                canRetryMissingLoss);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturn propose(Actor actor, String key, AssetReturnController.Proposal input) {
        var current = actors.revalidateLocked(actor);
        String hash = digest("propose", input);
        var replay = replay(current, "propose", key, hash, LoanViews.AssetReturn.class);
        if (replay != null) { return replay; }
        var asset = repository.lockAsset(input.assetId());
        if (asset.usingOrganizationId() == null) { throw new LoanFailure("RETURN_NOT_AVAILABLE", 409); }
        long owner = asset.owner();
        if (current.employeeId() != owner && !current.has(Role.ASSET_ADMIN)
                && !(current.has(Role.DEPARTMENT_ASSET_MANAGER)
                    && current.organizationId() == asset.usingOrganizationId())) {
            throw new LoanFailure("RETURN_FORBIDDEN", 403);
        }
        checkVersion(asset.version(), input.assetVersion());
        if (!List.of("BORROWED", "IN_USE").contains(asset.lifecycleStatus())
                || !"NORMAL".equals(asset.exceptionStatus()) || !"ACTIVE".equals(asset.cardStage())) {
            throw new LoanFailure("RETURN_NOT_AVAILABLE", 409);
        }
        var loans = repository.lockOpenLoanIds(input.assetId());
        if ("BORROWED".equals(asset.lifecycleStatus()) && loans.size() != 1) {
            throw new LoanFailure("RETURN_LOAN_CHANGED", 409);
        }
        Long loan = loans.isEmpty() ? null : loans.getFirst();
        String snapshot = repository.parameters(asset.parameterVersionId());
        db.update("INSERT INTO fams_asset_return (asset_id,loan_id,asset_version,responsible_employee_id,"
                + "using_organization_id,proposed_by,reason,parameter_snapshot_json,created_at)"
                + " VALUES (?,?,?,?,?,?,?,?,?)",
                input.assetId(), loan, input.assetVersion(), owner, asset.usingOrganizationId(), current.id(),
                input.reason(), snapshot, now());
        long id = lastId();
        db.update(
                "INSERT INTO fams_asset_business_lock (asset_id,business_type,business_id,business_item_id,acquired_at)"
                + " VALUES (?,'ASSET_RETURN',?,?,?)", input.assetId(), id, id, now());
        todo(id, "APPROVAL", "ASSET_ADMIN", null);
        audit(actor, current, id, "RETURN_PROPOSED", null, 0L, input);
        LOG.info("Proposed asset return actor={} returnId={} assetId={}", current.id(), id, input.assetId());
        return finish(current, "propose", key, hash, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturn proposeLossRecovery(Actor actor, String key, long assetId, long version,
            String reason, LossReturnPort.Source source) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.WAREHOUSE_OPERATOR);
        var asset = repository.lockAsset(assetId);
        var loans = repository.lockOpenLoanIds(assetId);
        Long owner = asset.owner();
        if (owner == null || asset.usingOrganizationId() == null
                || ("BORROWED".equals(asset.lifecycleStatus()) ? loans.size() != 1 : !loans.isEmpty())) {
            throw new LoanFailure("RETURN_LOAN_CHANGED", 409);
        }
        var parameters = json.readTree(repository.parameters(asset.parameterVersionId()));
        if (!(parameters instanceof tools.jackson.databind.node.ObjectNode snapshot)) {
            throw new LoanFailure("RETURN_PARAMETER_INVALID", 409);
        }
        snapshot.set("lossRecovery", json.valueToTree(source));
        db.update("INSERT INTO fams_asset_return (asset_id,loan_id,asset_version,responsible_employee_id,"
                + "using_organization_id,proposed_by,reason,parameter_snapshot_json,created_at)"
                + " VALUES (?,?,?,?,?,?,?,?,?)",
                assetId, loans.isEmpty() ? null : loans.getFirst(), version, owner,
                asset.usingOrganizationId(), current.id(), reason, json.writeValueAsString(snapshot), now());
        long id = lastId();
        assets.adoptLossRecovery(assetId, version, Long.parseLong(source.reportId()),
                Long.parseLong(source.lossItemId()), source.lockVersion(), id);
        todo(id, "APPROVAL", "ASSET_ADMIN", null);
        audit(actor, current, id, "RETURN_FROM_LOSS_RECOVERY", null, 0L, source);
        LOG.info("Proposed loss-recovery asset return actor={} returnId={} assetId={}", current.id(), id, assetId);
        return LoanViews.assetReturn(json, repository.lockReturn(id), null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturn resubmitLossRecovery(Actor actor, long id, long version, String key,
            String reason) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.ASSET_ADMIN);
        String hash = digest("resubmit-loss:" + id + ":" + version, reason);
        var prior = replay(current, "resubmit-loss", key, hash, LoanViews.AssetReturn.class);
        if (prior != null) { return prior; }
        var row = repository.lockReturn(id);
        state(row, version, "REJECTED");
        if (!linkedLoss(row)) { throw new LoanFailure("RETURN_LOSS_SOURCE_REQUIRED", 409); }
        currentAsset(row);
        requireRetainedLock(row);
        db.update("UPDATE fams_asset_return SET return_status='PENDING_APPROVAL',version=version+1 WHERE id=?", id);
        todo(id, "APPROVAL", "ASSET_ADMIN", null);
        audit(actor, current, id, "RETURN_LOSS_RESUBMITTED", version, version + 1, Map.of("reason", reason));
        LOG.info("Resubmitted loss-recovery asset return actor={} returnId={} version={}", current.id(), id, version);
        return finish(current, "resubmit-loss", key, hash, id);
    }

    private boolean linkedLoss(AssetReturnRepository.ReturnRow row) {
        return json.readTree(row.parameterSnapshotJson()).has("lossRecovery");
    }

    private void requireRetainedLock(AssetReturnRepository.ReturnRow row) {
        if (db.queryForList("SELECT id FROM fams_asset_business_lock WHERE asset_id=? AND business_type='ASSET_RETURN'"
                + " AND business_id=? AND business_item_id=? AND released_at IS NULL FOR UPDATE",
                Long.class, row.assetId(), row.id(), row.id()).size() != 1) {
            throw new LoanFailure("RETURN_LOCK_CHANGED", 409);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturn decide(Actor actor, long id, long version, String key,
            AssetReturnController.Decision input) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.ASSET_ADMIN);
        String hash = digest("decision:" + id + ":" + version, input);
        var replay = replay(current, "decision", key, hash, LoanViews.AssetReturn.class);
        if (replay != null) { return replay; }
        var row = repository.lockReturn(id);
        state(row, version, "PENDING_APPROVAL");
        if (linkedLoss(row)) { requireRetainedLock(row); }
        if (input.approved()) { currentAsset(row); }
        db.update("UPDATE fams_asset_return SET return_status=?,decided_by=?,decision_reason=?,decided_at=?,"
                + "version=version+1 WHERE id=?", input.approved() ? "WAITING_WAREHOUSE_CLAIM" : "REJECTED",
                current.id(), input.reason(), now(), id);
        closeTodos(id);
        if (input.approved()) { todo(id, "EXECUTION", "WAREHOUSE_OPERATOR", null); }
        else if (!linkedLoss(row)) { release(id, "RETURN_REJECTED"); }
        else { requireRetainedLock(row); }
        audit(actor, current, id, input.approved() ? "RETURN_APPROVED" : "RETURN_REJECTED", version, version + 1,
                input);
        LOG.info("Decided asset return actor={} returnId={} approved={} version={}",
                current.id(), id, input.approved(), version);
        return finish(current, "decision", key, hash, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturn claim(Actor actor, long id, long version, String key) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.WAREHOUSE_OPERATOR);
        String hash = digest("claim:" + id + ":" + version, Map.of());
        var replay = replay(current, "claim", key, hash, LoanViews.AssetReturn.class);
        if (replay != null) { return replay; }
        var row = repository.lockReturn(id);
        state(row, version, "WAITING_WAREHOUSE_CLAIM");
        currentAsset(row);
        db.update("UPDATE fams_asset_return SET return_status='WAREHOUSE_PROCESSING',processor_account_id=?,"
                + "version=version+1 WHERE id=?", current.id(), id);
        closeTodos(id);
        todo(id, "INSPECTION", "WAREHOUSE_OPERATOR", current.id());
        audit(actor, current, id, "RETURN_CLAIMED", version, version + 1, Map.of());
        LOG.info("Claimed asset return for warehouse inspection actor={} returnId={}", current.id(), id);
        return finish(current, "claim", key, hash, id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturn inspect(Actor actor, long id, long version, String key,
            AssetReturnController.Inspection input) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.WAREHOUSE_OPERATOR);
        var row = repository.lockReturn(id);
        if (row.processorAccountId() == null || row.processorAccountId() != current.id()) {
            throw new LoanFailure("RETURN_NOT_PROCESSOR", 403);
        }
        String hash = digest("inspect:" + id + ":" + version, input);
        var replay = replay(current, "inspect", key, hash, LoanViews.AssetReturn.class);
        if (replay != null) { return replay; }
        state(row, version, "WAREHOUSE_PROCESSING");
        currentAsset(row);
        requireInspectionVersion(input, row);
        long lockVersion = repository.lockVersion(row.assetId(), "ASSET_RETURN", id);
        if (lockVersion != input.lockVersion()) { throw new LoanFailure("RETURN_LOCK_CHANGED", 409); }
        boolean missing = "MISSING".equals(input.result());
        verifyInspectedTarget(missing, input, row);
        assets.inspect(row.assetId(), input.assetVersion(), input.result(), input.warehouseId(),
                input.locationId(), current.id(), id, clock.instant());
        if (!missing && row.loanId() != null) {
            if (db.update("UPDATE fams_loan SET relation_status='RETURNED',closed_at=?,updated_at=?,version=version+1"
                    + " WHERE id=? AND relation_status='OPEN'", now(), now(), row.loanId()) != 1) {
                throw new LoanFailure("RETURN_LOAN_CHANGED", 409);
            }
        }
        boolean damaged = "DAMAGED".equals(input.result());
        if (!missing) {
            release(id, damaged ? "TRANSFERRED_TO_FOLLOWUP" : "RETURN_ACCEPTED");
        }
        openInspectionFollowup(missing, damaged, id, row, current, input, actor);
        db.update("UPDATE fams_asset_return SET return_status=?,inspection_result=?,inspection_reason=?,warehouse_id=?,"
                + "location_id=?,completed_at=?,version=version+1 WHERE id=?", missing ? "TRANSFERRED" : "COMPLETED",
                input.result(), input.reason(), input.warehouseId(), input.locationId(), now(), id);
        closeTodos(id);
        if (!missing && row.loanId() != null && linkedLoss(row)) {
            reminders.refresh(row.loanId());
        }
        audit(actor, current, id, "RETURN_INSPECTED", version, version + 1, input);
        LOG.info("Completed asset return inspection actor={} returnId={} result={}", current.id(), id, input.result());
        return finish(current, "inspect", key, hash, id);
    }

    private static void requireInspectionVersion(AssetReturnController.Inspection input,
            AssetReturnRepository.ReturnRow row) {
        if (input.assetVersion() != row.assetVersion()
                || !List.of("NORMAL", "DAMAGED", "MISSING").contains(input.result())) {
            throw new LoanFailure("RETURN_INSPECTION_INVALID", 409);
        }
    }

    private void verifyInspectedTarget(boolean missing, AssetReturnController.Inspection input,
            AssetReturnRepository.ReturnRow row) {
        if (!missing) {
            if (input.observedCode() == null || input.observedCode().isBlank()) {
                throw new LoanFailure("RETURN_PHYSICAL_REQUIRED", 400); }
            handover.observedCode(row.assetId(), input.observedCode());
            target(input);
        } else {
            if (input.warehouseId() != null || input.locationId() != null) {
                throw new LoanFailure("RETURN_MISSING_TARGET_INVALID", 400);
            }
            if (input.missingLoss() == null) {
                throw new LoanFailure("RETURN_MISSING_LOSS_FACTS_REQUIRED", 400);
            }
        }
    }

    private void openInspectionFollowup(boolean missing, boolean damaged, long id,
            AssetReturnRepository.ReturnRow row, Current current, AssetReturnController.Inspection input,
            Actor actor) {
        if (missing || damaged) {
            String type = missing ? "LOST_REPORT" : "REPAIR";
            db.update("INSERT INTO fams_return_followup"
                    + " (return_id,asset_id,loan_id,business_type,processor_account_id,reason,created_at)"
                    + " VALUES (?,?,?,?,?,?,?)", id, row.assetId(), row.loanId(), type, current.id(),
                    input.reason(), now());
            long next = lastId();
            if (missing) {
                openMissing(actor, current, id, next, row.assetId(), input.assetVersion() + 1,
                        "ASSET_RETURN", id, input.lockVersion(), input.missingLoss());
            } else {
                db.update("INSERT INTO fams_asset_business_lock"
                        + " (asset_id,business_type,business_id,business_item_id,acquired_at)"
                        + " VALUES (?,'RETURN_REPAIR',?,?,?)", row.assetId(), next, next, now());
                db.update("INSERT INTO fams_todo (pool_type,business_type,business_id,todo_type,todo_status,opened_at)"
                        + " VALUES ('ASSET_ADMIN','RETURN_REPAIR',?,'FOLLOWUP','OPEN',?)", next, now());
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturn retryMissingLoss(Actor actor, long id, long version, String key,
            AssetReturnController.MissingRetry input) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.WAREHOUSE_OPERATOR);
        String hash = digest("missing-loss:" + id + ":" + version, input);
        var prior = replay(current, "missing-loss", key, hash, LoanViews.AssetReturn.class);
        if (prior != null) {
            return prior;
        }
        var row = repository.lockReturn(id);
        if (!"TRANSFERRED".equals(row.returnStatus()) || !"MISSING".equals(row.inspectionResult())) {
            throw new LoanFailure("RETURN_MISSING_STATE_CHANGED", 409);
        }
        var followup = repository.lockMissingFollowup(id);
        if (current.id() != followup.processorAccountId()) {
            throw new LoanFailure("RETURN_NOT_PROCESSOR", 403);
        }
        checkVersion(followup.version(), version);
        if (!"PENDING".equals(followup.followupStatus())) {
            throw new LoanFailure("RETURN_MISSING_STATE_CHANGED", 409);
        }
        long assetId = row.assetId();
        long followupId = followup.id();
        var asset = repository.lockAsset(assetId);
        checkVersion(asset.version(), input.assetVersion());
        long lockVersion = repository.lockVersion(assetId, "RETURN_LOST_REPORT", followupId);
        if (lockVersion != input.lockVersion()) {
            throw new LoanFailure("RETURN_LOCK_CHANGED", 409);
        }
        long assetVersion = input.assetVersion();
        if ("SEARCHING".equals(asset.exceptionStatus()) && lossReports.getObject().latest(followupId) == null) {
            assetVersion = assets.prepareLegacyMissingReturn(assetId, assetVersion, id, current.id(), clock.instant());
        }
        long report = openMissing(actor, current, id, followupId, assetId, assetVersion,
                "RETURN_LOST_REPORT", followupId, input.lockVersion(), input.facts());
        audit(actor, current, id, "RETURN_MISSING_REPORTED", row.version(), row.version(),
                Map.of("followupId", Long.toString(followupId), "reportId", Long.toString(report)));
        LOG.info("Retried missing-loss report actor={} returnId={} followupId={} reportId={}",
                current.id(), id, followupId, report);
        return finish(current, "missing-loss", key, hash, id);
    }

    private long openMissing(Actor actor, Current current, long returnId, long followupId, long assetId,
            long assetVersion, String lockType, long lockBusinessId, long lockVersion,
            AssetReturnController.MissingLoss input) {
        if (input.circumstances().strip().length() < 10) {
            throw new LoanFailure("RETURN_MISSING_LOSS_FACTS_REQUIRED", 400);
        }
        var facts = new ReturnLossOpeningPort.Facts(input.lastSeenAt(), input.lastLocation(), input.circumstances());
        long reportId;
        try {
            reportId = lossReports.getObject().open(actor,
                    new ReturnLossOpeningPort.Opening(returnId, followupId, assetId, assetVersion, current.id(),
                            facts));
        } catch (ReturnLossOpeningPort.Failure failure) {
            throw new LoanFailure(failure.getMessage(), failure.status());
        }
        if (db.update(
                "UPDATE fams_asset_business_lock SET business_type='LOST_REPORT',business_id=?,business_item_id=?,"
                + "lock_version=lock_version+1 WHERE asset_id=? AND business_type=? AND business_id=?"
                + " AND lock_version=? AND released_at IS NULL",
                reportId, reportId, assetId, lockType, lockBusinessId, lockVersion) != 1) {
            throw new LoanFailure("RETURN_LOCK_CHANGED", 409);
        }
        db.update("UPDATE fams_return_followup SET followup_status='ACCEPTED',version=version+1 WHERE id=?",
                followupId);
        db.update("UPDATE fams_todo SET todo_status='CLOSED',closed_at=? WHERE business_type='RETURN_LOST_REPORT'"
                + " AND business_id=? AND closed_at IS NULL", now(), followupId);
        return reportId;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void restoreMissing(long followupId, long assetId, long reportId) {
        long processor = repository.lockAcceptedMissingProcessor(followupId, assetId);
        if (db.update("UPDATE fams_asset_business_lock SET"
                + " business_type='RETURN_LOST_REPORT',business_id=?,business_item_id=?,"
                + "lock_version=lock_version+1 WHERE asset_id=? AND business_type='LOST_REPORT' AND business_id=?"
                + " AND business_item_id=? AND released_at IS NULL", followupId, followupId, assetId, reportId,
                reportId) != 1) {
            throw new LoanFailure("RETURN_LOCK_CHANGED", 409);
        }
        db.update("UPDATE fams_return_followup SET followup_status='PENDING',version=version+1 WHERE id=?", followupId);
        db.update("INSERT INTO fams_todo"
                + " (pool_type,assignee_account_id,business_type,business_id,todo_type,todo_status,opened_at)"
                + " VALUES ('WAREHOUSE_OPERATOR',?,'RETURN_LOST_REPORT',?,'FOLLOWUP','OPEN',?)",
                processor, followupId, now());
        LOG.info("Restored missing return followup to RETURN_LOST_REPORT lock followupId={} assetId={} reportId={}",
                followupId, assetId, reportId);
    }

    private void target(AssetReturnController.Inspection input) {
        if (input.warehouseId() == null || input.locationId() == null
                || input.warehouseVersion() == null || input.locationVersion() == null) {
            throw new LoanFailure("RETURN_TARGET_REQUIRED", 400);
        }
        var warehouse = repository.lockWarehouse(input.warehouseId());
        var location = repository.lockLocation(input.locationId());
        if (!"ACTIVE".equals(warehouse.status()) || !"ACTIVE".equals(location.status())
                || location.warehouseId() == null || !location.warehouseId().equals(input.warehouseId())
                || !"BIN".equals(location.locationType())) {
            throw new LoanFailure("RETURN_TARGET_INVALID", 409); }
        checkVersion(warehouse.version(), input.warehouseVersion());
        checkVersion(location.version(), input.locationVersion());
    }

    private void currentAsset(AssetReturnRepository.ReturnRow row) {
        var asset = repository.lockAsset(row.assetId());
        checkVersion(asset.version(), row.assetVersion());
        if (!"NORMAL".equals(asset.exceptionStatus())
                || !List.of("BORROWED", "IN_USE").contains(asset.lifecycleStatus())) {
            throw new LoanFailure("RETURN_ASSET_CHANGED", 409);
        }
    }

    private void visible(Current current, AssetReturnRepository.ReturnRow row) {
        if (!current.globalApplicant() && current.employeeId() != row.responsibleEmployeeId()
                && !(current.has(Role.DEPARTMENT_ASSET_MANAGER)
                        && current.organizationId() == row.usingOrganizationId())) {
            throw new LoanFailure("RETURN_NOT_FOUND", 404);
        }
    }

    private void role(Current current, Role role) {
        if (!current.has(role)) { throw new LoanFailure("RETURN_FORBIDDEN", 403); }
    }

    private void state(AssetReturnRepository.ReturnRow row, long version, String state) {
        checkVersion(row.version(), version);
        if (!state.equals(row.returnStatus())) { throw new LoanFailure("RETURN_STATE_CHANGED", 409); }
    }

    private void checkVersion(long actual, long version) {
        if (actual != version) { throw new LoanFailure("RETURN_VERSION_CONFLICT", 409); }
    }

    private void release(long id, String reason) {
        if (db.update("UPDATE fams_asset_business_lock SET released_at=?,release_reason=?,lock_version=lock_version+1"
                + " WHERE business_type='ASSET_RETURN' AND business_id=? AND released_at IS NULL", now(), reason,
                id) != 1) {
            throw new LoanFailure("RETURN_LOCK_CHANGED", 409);
        }
    }

    private void todo(long id, String type, String pool, Long owner) {
        db.update("INSERT INTO fams_todo"
                + " (pool_type,assignee_account_id,business_type,business_id,todo_type,todo_status,opened_at)"
                + " VALUES (?,?,'ASSET_RETURN',?,?,'OPEN',?)", pool, owner, id, type, now());
    }

    private void closeTodos(long id) {
        db.update("UPDATE fams_todo SET todo_status='CLOSED',closed_at=? WHERE business_type='ASSET_RETURN'"
                + " AND business_id=? AND closed_at IS NULL", now(), id);
    }

    private void audit(Actor actor, Current current, long id, String action, Long before, Long after, Object detail) {
        db.update(
                "INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,resource_id,"
                + "before_version,after_version,occurred_at,detail_json) VALUES (?,?,?,?,'ASSET_RETURN',?,?,?,?,?)",
                actor.requestId().toString(), current.id(),
                current.roles().stream().map(Enum::name).sorted().findFirst().orElseThrow(),
                action, id, before, after, now(), json.writeValueAsString(detail));
    }

    private <T extends LoanViews.Reply> T replay(
            Current current, String action, String key, String hash, Class<T> type) {
        var row = repository.lockReceipt(current.id(), "return:" + action, key, now());
        if (row == null) {
            db.update("DELETE FROM fams_idempotency_record WHERE actor_account_id=? AND operation_id=?"
                    + " AND idempotency_key=? AND expires_at<=?", current.id(), "return:" + action, key, now());
            return null;
        }
        if (!hash.equals(row.payloadSha256())) { throw new LoanFailure("RETURN_IDEMPOTENCY_CONFLICT", 409); }
        return json.readValue(row.responseBodyJson(), type);
    }

    private LoanViews.AssetReturn finish(Current current, String action, String key, String hash, long id) {
        var result = LoanViews.assetReturn(json, repository.lockReturn(id), null);
        db.update("INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,payload_sha256,"
                + "result_status,http_status,response_body_json,resource_type,resource_id,resource_version,"
                + "created_at,completed_at,expires_at)"
                + " VALUES (?,?,?,?,'SUCCEEDED',200,?,'ASSET_RETURN',?,?,?,?,?)", current.id(), "return:" + action,
                key, hash, json.writeValueAsString(result), id, result.version(), now(), now(),
                Timestamp.from(clock.instant().plusSeconds(86400)));
        return result;
    }

    private long lastId() { return java.util.Objects.requireNonNull(
            db.queryForObject("SELECT LAST_INSERT_ID()", Long.class), "RETURN_ID_MISSING"); }
    private Timestamp now() { return Timestamp.from(clock.instant()); }
    private String digest(String prefix, Object input) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest((prefix + "\n" + json.writeValueAsString(input))
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
}
