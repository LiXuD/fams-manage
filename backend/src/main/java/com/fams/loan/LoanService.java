package com.fams.loan;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.business.BorrowRequestDatePort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.HexFormat;

/** Dates change only through one administrator's decision; overdue never mutates asset custody. */
@Service
@Profile("fams-product")
class LoanService {
    private static final Logger LOG = LoggerFactory.getLogger(LoanService.class);

    private record DueDate(long version, LocalDate expectedReturnDate, String parameterSnapshotJson) {}

    private final JdbcTemplate db;
    private final LoanRepository repository;
    private final ObjectMapper json;
    private final Clock clock;
    private final RequisitionActorContext actors;
    private final BorrowRequestDatePort requests;

    LoanService(JdbcTemplate db, LoanRepository repository, ObjectMapper json, Clock clock,
            RequisitionActorContext actors, BorrowRequestDatePort requests) {
        this.db = db;
        this.repository = repository;
        this.json = json;
        this.clock = clock;
        this.actors = actors;
        this.requests = requests;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanViews.Page<LoanViews.Loan> list(Actor actor, int page, int size) {
        LOG.debug("Listing loans actor={} page={} size={}", actor.id(), page, size);
        var current = actors.revalidateLocked(actor);
        boolean departmentManager = current.has(Role.DEPARTMENT_ASSET_MANAGER);
        long total = repository.countLoans(current.globalApplicant(), current.employeeId(),
                departmentManager, current.organizationId());
        var rows = repository.listLoans(current.globalApplicant(), current.employeeId(),
                departmentManager, current.organizationId(), size, (page - 1) * size);
        return new LoanViews.Page<>(rows.stream().map(row -> LoanViews.loan(json, clock, row.loan(), row.asset())).toList(),
                total, page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BorrowRequestDatePort.BorrowRequestChoicePage eligibleRequests(Actor actor, int page, int size) {
        LOG.debug("Listing eligible borrow requests actor={} page={} size={}", actor.id(), page, size);
        var current = actors.revalidateLocked(actor);
        return requests.eligible(current.id(), current.has(Role.ASSET_ADMIN),
                current.has(Role.WAREHOUSE_OPERATOR), page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanViews.LoanDetail get(Actor actor, long id) {
        LOG.debug("Reading loan detail actor={} loanId={}", actor.id(), id);
        var current = actors.revalidateLocked(actor);
        var loan = repository.lockLoan(id);
        visible(current, loan);
        var base = LoanViews.loan(json, clock, loan, repository.asset(loan.assetId()));
        return LoanViews.loanDetail(base,
                repository.extensions(id).stream().map(LoanViews::extension).toList(),
                repository.reminders(id).stream().map(LoanViews::reminder).toList());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanViews.Page<LoanViews.Extension> extensions(Actor actor, int page, int size) {
        LOG.debug("Listing loan extensions actor={} page={} size={}", actor.id(), page, size);
        var current = actors.revalidateLocked(actor);
        boolean administrator = current.has(Role.ASSET_ADMIN);
        var rows = repository.listExtensions(administrator, current.id(), size, (page - 1) * size);
        long total = repository.countExtensions(administrator, current.id());
        return new LoanViews.Page<>(rows.stream().map(LoanViews::extension).toList(), total, page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.Extension propose(Actor actor, long id, boolean beforeReceipt, long version,
            String key, LoanController.Extension input) {
        var current = actors.revalidateLocked(actor);
        String hash = digest("extend:" + id + ":" + beforeReceipt + ":" + version, input);
        if (beforeReceipt) {
            var request = requestSnapshot(id);
            var owners = db.queryForList("SELECT processor_account_id FROM fams_requisition_ownership"
                    + " WHERE request_id=? AND archived_at IS NULL", Long.class, id);
            Long owner = owners.isEmpty() ? null : owners.getFirst();
            if (!current.has(Role.ASSET_ADMIN) && current.id() != request.creatorAccountId()
                    && (owner == null || current.id() != owner || !current.has(Role.WAREHOUSE_OPERATOR))) {
                throw new LoanFailure("LOAN_FORBIDDEN", 403);
            }
        } else {
            var loan = repository.lockLoan(id);
            visible(current, loan);
            if (current.employeeId() != loan.borrowerEmployeeId()
                    && !current.has(Role.ASSET_ADMIN)) {
                throw new LoanFailure("LOAN_FORBIDDEN", 403);
            }
        }
        var replay = replay(current, "propose", key, hash, LoanViews.Extension.class);
        if (replay != null) { return replay; }
        var target = target(id, beforeReceipt, true);
        checkVersion(target.version(), version);
        LocalDate old = target.expectedReturnDate();
        if (!input.expectedReturnDate().isAfter(old) || !input.expectedReturnDate().isAfter(today(target))) {
            throw new LoanFailure("LOAN_RETURN_DATE_INVALID", 400);
        }
        db.update("INSERT INTO fams_loan_extension (loan_id,request_id,target_version,original_due_date,"
                + "requested_due_date,reason,proposed_by,created_at) VALUES (?,?,?,?,?,?,?,?)",
                beforeReceipt ? null : id, beforeReceipt ? id : null, version, old,
                input.expectedReturnDate(), input.reason(), current.id(), now());
        long extension = java.util.Objects.requireNonNull(
                db.queryForObject("SELECT LAST_INSERT_ID()", Long.class), "LOAN_ID_MISSING");
        db.update("INSERT INTO fams_todo (pool_type,business_type,business_id,todo_type,todo_status,opened_at)"
                + " VALUES ('ASSET_ADMIN','LOAN_EXTENSION',?,'APPROVAL','OPEN',?)", extension, now());
        audit(actor, current, "LOAN_EXTENSION_PROPOSED", extension, null, 0L,
                Map.of("reason", input.reason(), "originalReturnDate", old.toString(),
                        "requestedReturnDate", input.expectedReturnDate().toString()));
        LOG.info("Proposed loan extension actor={} extensionId={} targetId={} beforeReceipt={}",
                current.id(), extension, id, beforeReceipt);
        return finish(current, "propose", key, hash,
                LoanViews.extension(repository.extension(extension, false)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.Extension decide(Actor actor, long id, long version, String key, LoanController.Decision input) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) { throw new LoanFailure("LOAN_FORBIDDEN", 403); }
        String hash = digest("decision:" + id + ":" + version, input);
        var replay = replay(current, "decision", key, hash, LoanViews.Extension.class);
        if (replay != null) { return replay; }
        var extension = repository.extension(id, true);
        checkVersion(extension.version(), version);
        if (!"PENDING".equals(extension.extensionStatus())) {
            throw new LoanFailure("LOAN_ALREADY_DECIDED", 409); }
        boolean beforeReceipt = extension.loanId() == null;
        long targetId = beforeReceipt ? extension.requestId() : extension.loanId();
        var target = target(targetId, beforeReceipt, input.approved());
        LocalDate today = today(target);
        LocalDate old = extension.originalDueDate();
        if (input.approved()) {
            checkVersion(target.version(), extension.targetVersion());
            if (!old.equals(target.expectedReturnDate())
                    || !extension.requestedDueDate().isAfter(today)) {
                throw new LoanFailure("LOAN_TARGET_CHANGED", 409);
            }
            if (beforeReceipt) {
                requests.extend(targetId, extension.targetVersion(), extension.requestedDueDate(),
                        clock.instant());
            } else {
                db.update("UPDATE fams_loan SET expected_return_date=?,version=version+1,updated_at=? WHERE id=?",
                        extension.requestedDueDate(), now(), targetId);
            }
        }
        db.update("UPDATE fams_loan_extension SET extension_status=?,decided_by=?,decision_reason=?,"
                + "decided_business_date=?,overdue_from=?,overdue_through=?,decided_at=?,version=version+1 WHERE id=?",
                input.approved() ? "APPROVED" : "REJECTED", current.id(), input.reason(), today,
                old.isBefore(today) ? old.plusDays(1) : null, old.isBefore(today) ? today : null, now(), id);
        db.update("UPDATE fams_todo SET todo_status='CLOSED',closed_at=? WHERE business_type='LOAN_EXTENSION'"
                + " AND business_id=? AND closed_at IS NULL", now(), id);
        audit(actor, current, input.approved() ? "LOAN_EXTENSION_APPROVED" : "LOAN_EXTENSION_REJECTED",
                id, version, version + 1, Map.of("reason", input.reason(), "targetId", Long.toString(targetId)));
        LOG.info("Decided loan extension actor={} extensionId={} approved={} targetId={}",
                current.id(), id, input.approved(), targetId);
        return finish(current, "decision", key, hash,
                LoanViews.extension(repository.extension(id, false)));
    }

    private BorrowRequestDatePort.BorrowRequestSnapshot requestSnapshot(long id) {
        try { return requests.snapshot(id); }
        catch (IllegalStateException failure) {
            throw new LoanFailure(failure.getMessage(),
                    "LOAN_TARGET_NOT_FOUND".equals(failure.getMessage()) ? 404 : 409);
        }
    }

    private void audit(Actor actor, Current current, String action, long id, Long before, Long after,
            Map<String, Object> detail) {
        String role = current.has(Role.ASSET_ADMIN) ? Role.ASSET_ADMIN.name()
                : current.roles().stream().map(Enum::name).sorted().findFirst().orElseThrow();
        db.update("INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,"
                + "resource_id,before_version,after_version,occurred_at,detail_json)"
                + " VALUES (?,?,?,?,'LOAN_EXTENSION',?,?,?,?,?)", actor.requestId().toString(), current.id(),
                role, action, id, before, after, now(), json.writeValueAsString(detail));
    }

    private DueDate target(long id, boolean beforeReceipt, boolean requireOpen) {
        if (beforeReceipt) {
            BorrowRequestDatePort.BorrowRequestSnapshot request;
            if (requireOpen) {
                try { request = requests.outstanding(id); }
                catch (IllegalStateException failure) { throw new LoanFailure(failure.getMessage(), 409); }
            } else {
                request = requestSnapshot(id);
            }
            return new DueDate(request.version(), request.expectedReturnDate(), request.parameterSnapshotJson());
        }
        var loan = repository.lockLoan(id);
        if (requireOpen) {
            if (!"OPEN".equals(loan.relationStatus())) { throw new LoanFailure("LOAN_CLOSED", 409); }
            String exception = db.queryForObject("SELECT exception_status FROM fams_asset WHERE id=? FOR UPDATE",
                    String.class, loan.assetId());
            if ("LOST".equals(exception)) { throw new LoanFailure("LOAN_LOST_LIABILITY", 409); }
        }
        return new DueDate(loan.version(), loan.expectedReturnDate(), loan.parameterSnapshotJson());
    }

    private void visible(Current current, LoanRepository.LoanRow loan) {
        if (!current.globalApplicant() && current.employeeId() != loan.borrowerEmployeeId()
                && !(current.has(Role.DEPARTMENT_ASSET_MANAGER)
                    && current.organizationId() == loan.usingOrganizationId())) {
            throw new LoanFailure("LOAN_NOT_FOUND", 404);
        }
    }

    private <T extends LoanViews.Reply> T replay(
            Current current, String action, String key, String hash, Class<T> type) {
        var row = repository.lockReceipt(current.id(), "loan:" + action, key);
        if (row == null) { return null; }
        Timestamp expiry = java.util.Objects.requireNonNull(
                db.queryForObject("SELECT expires_at FROM fams_idempotency_record WHERE id=?",
                        Timestamp.class, row.id()), "LOAN_REPLAY_EXPIRY_MISSING");
        if (!expiry.toInstant().isAfter(clock.instant())) {
            db.update("DELETE FROM fams_idempotency_record WHERE id=?", row.id());
            return null;
        }
        if (!hash.equals(row.payloadSha256())) { throw new LoanFailure("LOAN_IDEMPOTENCY_CONFLICT", 409); }
        // Each response is owned by the currently revalidated proposer or administrator account.
        return json.readValue(row.responseBodyJson(), type);
    }

    private <T extends LoanViews.Reply> T finish(Current current, String action, String key, String hash, T result) {
        db.update("INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,"
                + "payload_sha256,result_status,http_status,response_body_json,resource_type,resource_id,"
                + "resource_version,created_at,completed_at,expires_at)"
                + " VALUES (?,?,?,?,'SUCCEEDED',200,?,'LOAN_EXTENSION',?,?,?,?,?)",
                current.id(), "loan:" + action, key, hash, json.writeValueAsString(result), result.id(),
                result.version(), now(), now(), Timestamp.from(clock.instant().plusSeconds(86400)));
        return result;
    }

    private void checkVersion(long actual, long expected) {
        if (actual != expected) { throw new LoanFailure("LOAN_VERSION_CONFLICT", 409); }
    }

    private LocalDate today(DueDate row) {
        return LoanViews.today(json, clock, row.parameterSnapshotJson());
    }

    private Timestamp now() { return Timestamp.from(clock.instant()); }

    private String digest(String prefix, Object body) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest((prefix + "\n" + json.writeValueAsString(body))
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
}
