package com.fams.repair;

import com.fams.asset.AssetFactoryRepairPort;
import com.fams.attachment.AttachmentEvidencePort;
import com.fams.attachment.AttachmentIntake;
import com.fams.attachment.AttachmentRegistry;
import com.fams.attachment.MalwareScanner;
import com.fams.auth.RepairCostAccess;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.repair.RepairFactoryHeaderRepository.Header;
import com.fasterxml.jackson.annotation.JsonProperty;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Factory-private data never enters the common repair event detail. */
@Service
@Profile("fams-product")
public class RepairFactoryService implements FactoryRepairLossPort {
    private record ScopeOpinion(
            long id,
            String judgement,
            String method,
            @JsonProperty("opinion_result") String opinionResult,
            @JsonProperty("occurred_at") String occurredAt,
            @JsonProperty("attachment_ids_json") JsonNode attachmentIdsJson,
            @JsonProperty("actor_account_id") long actorAccountId) {}

    private final RepairCostAccess costAccess;
    private final JdbcTemplate db;
    private final RepairWorkflowWrites workflowWrites;
    private final RepairFactoryFactsRepository facts;
    private final RepairReadRepository repairsRead;
    private final RepairCollaborationRepository collaboration;
    private final RepairFactoryHeaderRepository headers;
    private final RepairFactoryScopeRepository scopes;
    private final RepairFactoryRoundRepository factoryRounds;
    private final RepairFactoryReplacementRepository factoryReplacements;
    private final ObjectMapper json;
    private final Clock clock;
    private final RequisitionActorContext actors;
    private final AssetFactoryRepairPort assets;
    private final RepairFactoryGuard factory;
    private final ObjectProvider<AttachmentEvidencePort> evidence;
    private final ObjectProvider<AttachmentRegistry> attachments;
    private final com.fams.asset.AssetFactoryReplacementPort replacements;
    private final com.fams.inbound.FactoryReplacementInboundPort replacementInbound;

    public RepairFactoryService(
            RepairCostAccess costAccess,
            JdbcTemplate db,
            RepairFactoryFactsRepository facts,
            RepairReadRepository repairsRead,
            RepairCollaborationRepository collaboration,
            RepairFactoryHeaderRepository headers,
            RepairFactoryScopeRepository scopes,
            RepairFactoryRoundRepository factoryRounds,
            RepairFactoryReplacementRepository factoryReplacements,
            ObjectMapper json,
            Clock clock,
            RequisitionActorContext actors,
            AssetFactoryRepairPort assets,
            RepairFactoryGuard factory,
            ObjectProvider<AttachmentEvidencePort> evidence,
            ObjectProvider<AttachmentRegistry> attachments,
            com.fams.asset.AssetFactoryReplacementPort replacements,
            com.fams.inbound.FactoryReplacementInboundPort replacementInbound) {
        this.costAccess = costAccess;
        this.db = db;
        this.facts = facts;
        this.repairsRead = repairsRead;
        this.collaboration = collaboration;
        this.headers = headers;
        this.scopes = scopes;
        this.factoryRounds = factoryRounds;
        this.factoryReplacements = factoryReplacements;
        this.json = json;
        this.clock = clock;
        this.workflowWrites = new RepairWorkflowWrites(db, json, clock);
        this.actors = actors;
        this.assets = assets;
        this.factory = factory;
        this.evidence = evidence;
        this.attachments = attachments;
        this.replacements = replacements;
        this.replacementInbound = replacementInbound;
    }

    /** Joins the original single administrator decision; it does not perform a second approval. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void approveInitially(Actor actor, long id, long beforeVersion, String reason) {
        approveInitially(actor, id, beforeVersion, reason, null, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void approveInitially(
            Actor actor,
            long id,
            long beforeVersion,
            String reason,
            String costPolicy,
            String costLimit) {
        var policy = RepairFactoryCostPolicy.parse(costPolicy, costLimit);
        var current = reader(actor);
        if (!current.has(Role.ASSET_ADMIN)) {
            throw new RepairFailure(403, "REPAIR_FACTORY_ADMIN_REQUIRED");
        }
        var row = header(id);
        if (!"NO_COST".equals(policy.mode())) {
            requireCost(current);
        }
        if (row.version() != beforeVersion + 1
                || !"INTERNAL_OR_FACTORY".equals(row.allowedMethod())
                || row.approvalSnapshotJson() == null
                || !List.of("WAITING_WAREHOUSE_CLAIM", "WAREHOUSE_PROCESSING")
                        .contains(row.repairStatus())
                || scope(id, "PENDING") != null
                || scope(id, "APPROVED") != null) {
            throw new RepairFailure(409, "REPAIR_FACTORY_INITIAL_SCOPE_NOT_AVAILABLE");
        }
        var frozen = new LinkedHashMap<String, Object>();
        frozen.put("source", "INITIAL_SINGLE_REPAIR_DECISION");
        frozen.put("requestVersion", beforeVersion);
        frozen.put("allowedMethod", policy.method());
        frozen.put("costPolicy", policy.mode());
        frozen.put("costLimit", policy.limit() == null ? null : policy.limit().toPlainString());
        frozen.put("reason", reason.strip());
        frozen.put("repairApproval", json.readTree(row.approvalSnapshotJson()));
        String body = json.writeValueAsString(frozen);
        db.update(
                "INSERT INTO"
                    + " fams_repair_factory_scope(repair_id,scope_status,allowed_method,cost_policy,cost_limit,request_snapshot_json,request_reason,requested_by,requested_at,decision_snapshot_json,decision_reason,decided_by,decided_at)"
                    + " VALUES (?,'APPROVED',?,?,?,?,?,?,?,?,?,?,?)",
                id,
                policy.method(),
                policy.mode(),
                policy.limit(),
                body,
                reason.strip(),
                current.id(),
                now(),
                body,
                reason.strip(),
                current.id(),
                now());
        long scopeId = lastId();
        audit(
                actor,
                current,
                row.id(),
                beforeVersion,
                "FACTORY_SCOPE_APPROVED",
                scopeId,
                null,
                beforeVersion + 1,
                frozen,
                Role.ASSET_ADMIN);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryDetail get(Actor actor, long id) {
        var current = reader(actor);
        var row = header(id);
        readable(current, row);
        var pending = scope(id, "PENDING");
        var approved = scope(id, "APPROVED");
        var active = factory.active(id);
        var access = new FactoryAccess(owner(current, row), "WAREHOUSE_PROCESSING".equals(row.repairStatus()));
        Long lockVersion = lockVersion(row);
        var pendingScope = pending == null ? null : RepairViews.factoryScope(json, pending);
        var approvedScope = approved == null ? null : RepairViews.factoryScope(json, approved);
        var activeRound = active == null ? null : roundView(active);
        var summary = factory.summary(id);
        boolean visible = costAccess.mayRead(current);
        if (!visible) {
            pendingScope = RepairFactoryRedaction.scope(pendingScope);
            approvedScope = RepairFactoryRedaction.scope(approvedScope);
            activeRound = RepairFactoryRedaction.round(activeRound);
        }
        var costSummary = visible ? costs().summary(id) : null;
        return RepairViews.factoryDetail(
                row,
                lockVersion,
                pendingScope,
                approvedScope,
                activeRound,
                summary,
                evidence.getIfAvailable() != null,
                costSummary,
                factoryActions(id, current, access, pending, approved != null, active, visible));
    }

    private record FactoryAccess(boolean owner, boolean processing) { }

    private RepairViews.FactoryActions factoryActions(long id, Current current, FactoryAccess access,
            RepairFactoryScopeRepository.Scope pending, boolean approved, RepairFactoryRoundRepository.Round active,
            boolean visible) {
        boolean processing = access.processing();
        boolean manages = access.owner() && processing;
        boolean canDecide = mayDecideScope(current, processing, pending, visible);
        boolean canWithdraw = processing && pending != null;
        boolean activeOwner = manages && active != null;
        boolean pendingDispatch = activeOwner && "PENDING_DISPATCH".equals(active.roundStatus());
        boolean canReceive = activeOwner && "DISPATCHED".equals(active.roundStatus())
                && !originalDestroyed(id, active.id());
        // Reuse one eligibility check for scope, round and cost actions in this repeatable-read transaction.
        boolean ready = readyForScope(id, manages, pending, active, visible);
        boolean readyForRound = ready && active == null;
        return new RepairViews.FactoryActions(readyForRound && !approved, canDecide, canWithdraw,
                readyForRound && approved, pendingDispatch, pendingDispatch, canReceive, activeOwner,
                    ready && visible);
    }

    private static boolean mayDecideScope(Current current, boolean processing,
            RepairFactoryScopeRepository.Scope pending, boolean visible) {
        return current.has(Role.ASSET_ADMIN) && processing && pending != null
                && (visible || "NO_COST".equals(pending.costPolicy()));
    }

    private boolean readyForScope(long id, boolean manages, RepairFactoryScopeRepository.Scope pending,
            RepairFactoryRoundRepository.Round active, boolean visible) {
        if (!manages || pending != null || active != null && !visible) {
            return false;
        }
        return handled(id) && !outstanding(id);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, noRollbackFor = RepairConflict.class)
    public RepairViews.Page<RepairViews.FactoryRoundView> rounds(
            Actor actor, long id, int page, int size) {
        var current = reader(actor);
        readable(current, header(id));
        boolean visible = costAccess.mayRead(current);
        return new RepairViews.Page<>(
                factoryRounds.list(id, size, ((long) page - 1) * size).stream()
                        .map(this::roundView)
                        .map(item -> visible ? item : RepairFactoryRedaction.round(item))
                        .toList(),
                count("fams_repair_factory_round", id),
                page,
                size);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryRoundView round(Actor actor, long id, long round) {
        var current = reader(actor);
        var repair = header(id);
        readable(current, repair);
        var selected = round(id, round);
        var base = roundView(selected);
        boolean writable =
                owner(current, repair)
                        && "WAREHOUSE_PROCESSING".equals(repair.repairStatus());
        var actions =
                new RepairViews.FactoryRoundActions(
                        writable,
                        writable && selected.actualCost() == null,
                        writable && selected.actualCost() == null);
        var evidenceRows = facts.evidence(id, round).stream().map(RepairViews::factoryEvidence).toList();
        var port = evidence.getIfAvailable();
        var detail = base.withRoundDetail(
                actions,
                evidenceRows,
                port == null
                        ? List.of()
                        : fileProjection(port.list("REPAIR_FACTORY", round)));
        return costAccess.mayRead(current) ? detail : RepairFactoryRedaction.round(detail);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, noRollbackFor = RepairConflict.class)
    public RepairViews.Page<RepairViews.FactoryEventRow> history(
            Actor actor, long id, int page, int size) {
        var current = reader(actor);
        readable(current, header(id));
        boolean visible = costAccess.mayRead(current);
        return new RepairViews.Page<>(
                facts.history(id, size, ((long) page - 1) * size).stream()
                        .map(event -> RepairViews.factoryEvent(json, event))
                        .map(item -> visible ? item : RepairFactoryRedaction.event(item)).toList(),
                count("fams_repair_factory_event", id),
                page,
                size);
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply requestScope(
            Actor actor, long id, long version, UUID key, RepairFactoryInput.ScopeRequest input) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        if (input.costPolicy() != null) {
            requireCost(current);
        }
        String operation = "FACTORY_SCOPE_REQUEST:" + id;
        String fingerprint = hash(operation, version, input);
        var prior = replay(actor, current, row, operation, key, fingerprint);
        if (prior != null) {
            return prior;
        }
        guard(
                actor,
                current,
                row,
                version,
                input.assetVersion(),
                input.ownershipVersion(),
                input.lockVersion());
        var policy = RepairFactoryCostPolicy.parse(input.costPolicy(), input.costLimit());
        boolean replacement = input.costPolicy() != null;
        if (scope(id, "PENDING") != null
                || !replacement && (scope(id, "APPROVED") != null || factory.active(id) != null)
                || !handled(id)
                || outstanding(id)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_SCOPE_NOT_AVAILABLE");
        }
        var basis = basis(row, input.lockVersion());
        basis.put("costBasis", costs().basis(id));
        db.update(
                "INSERT INTO"
                    + " fams_repair_factory_scope(repair_id,request_snapshot_json,request_reason,requested_by,requested_at,allowed_method,cost_policy,cost_limit)"
                    + " VALUES (?,?,?,?,?,?,?,?)",
                id,
                json.writeValueAsString(basis),
                input.reason().strip(),
                current.id(),
                now(),
                policy.method(),
                policy.mode(),
                policy.limit());
        long scope = lastId();
        workflowWrites.todo(id, "FACTORY_SCOPE_APPROVAL", "ASSET_ADMIN", null);
        advance(
                actor,
                current,
                row,
                "FACTORY_SCOPE_REQUESTED",
                scope,
                null,
                input,
                Role.WAREHOUSE_OPERATOR);
        return remember(current, operation, key, fingerprint, id, scope, null);
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply decideScope(
            Actor actor, long id, long version, UUID key, RepairFactoryInput.ScopeDecision input) {
        var current = reader(actor);
        if (!current.has(Role.ASSET_ADMIN)) {
            throw new RepairFailure(403, "REPAIR_FACTORY_ADMIN_REQUIRED");
        }
        var row = header(id);
        String operation = "FACTORY_SCOPE_DECIDE:" + id;
        String fingerprint = hash(operation, version, input);
        var prior = replay(actor, current, row, operation, key, fingerprint);
        if (prior != null) {
            return prior;
        }
        return endScope(actor, current, row, version, key, operation, fingerprint, input, false);
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply withdrawScope(
            Actor actor, long id, long version, UUID key, RepairFactoryInput.ScopeDecision input) {
        var current = reader(actor);
        var row = header(id);
        readable(current, row);
        if (!"WITHDRAW".equals(input.result())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_SCOPE_RESULT_INVALID");
        }
        String operation = "FACTORY_SCOPE_WITHDRAW:" + id;
        String fingerprint = hash(operation, version, input);
        var prior = replay(actor, current, row, operation, key, fingerprint);
        if (prior != null) {
            return prior;
        }
        return endScope(actor, current, row, version, key, operation, fingerprint, input, true);
    }

    private RepairViews.FactoryReply endScope(
            Actor actor,
            Current current,
            Header row,
            long version,
            UUID key,
            String operation,
            String fingerprint,
            RepairFactoryInput.ScopeDecision input,
            boolean withdrawing) {
        processing(actor, current, row, version);
        var pending = scope(row.id(), "PENDING");
        if (pending == null
                || pending.id() != input.scopeId()
                || pending.version() != input.scopeVersion()) {
            conflict(actor, current, row, "REPAIR_FACTORY_SCOPE_CHANGED");
        }
        if (!withdrawing && !"NO_COST".equals(pending.costPolicy())) {
            requireCost(current);
        }
        if (!withdrawing && !List.of("APPROVE", "REJECT").contains(input.result())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_SCOPE_RESULT_INVALID");
        }
        var original = json.readTree(pending.requestSnapshotJson());
        validateScopeApproval(input, row, original, actor, current, pending);
        lock(row, original.path("lockVersion").asLong());
        var frozen = new LinkedHashMap<String, Object>();
        frozen.put("request", original);
        frozen.put("currentBasis", basis(row, original.path("lockVersion").asLong()));
        frozen.put("decision", input);
        frozen.put("technicalOpinions", collaboration.approvalOpinions(row.id()).stream()
                .map(opinion -> new ScopeOpinion(opinion.id(), opinion.judgement(), opinion.method(),
                        opinion.opinionResult(), RepairViews.timeValue(opinion.occurredAt()),
                        json.readTree(opinion.attachmentIdsJson()), opinion.actorAccountId()))
                .toList());
        String status =
                withdrawing
                        ? "WITHDRAWN"
                        : "APPROVE".equals(input.result()) ? "APPROVED" : "REJECTED";
        db.update(
                "UPDATE fams_repair_factory_scope SET"
                    + " scope_status=?,decision_snapshot_json=?,decision_reason=?,decided_by=?,decided_at=?,version=version+1"
                    + " WHERE id=? AND version=?",
                status,
                json.writeValueAsString(frozen),
                input.reason().strip(),
                current.id(),
                now(),
                input.scopeId(),
                input.scopeVersion());
        closeTodo(row.id(), "FACTORY_SCOPE_APPROVAL");
        syncCostTodo(row);
        Role role = current.has(Role.ASSET_ADMIN) ? Role.ASSET_ADMIN : Role.WAREHOUSE_OPERATOR;
        advance(
                actor,
                current,
                row,
                "FACTORY_SCOPE_" + status,
                input.scopeId(),
                null,
                frozen,
                role);
        return remember(
                current, operation, key, fingerprint, row.id(), input.scopeId(), null);
    }

    private void validateScopeApproval(RepairFactoryInput.ScopeDecision input,
            RepairFactoryHeaderRepository.Header row, JsonNode original, RequisitionActorContext.Actor actor,
            RequisitionActorContext.Current current, RepairFactoryScopeRepository.Scope pending) {
        if ("APPROVE".equals(input.result())
                && (row.assetVersion() != original.path("assetVersion").asLong()
                        || row.ownershipVersion()
                                != original.path("ownershipVersion").asLong()
                        || row.processorAccountId()
                                != original.path("processorAccountId").asLong())) {
            conflict(actor, current, row, "REPAIR_FACTORY_SCOPE_BASIS_CHANGED");
        }
        if ("APPROVE".equals(input.result())) {
            var policy = costs().policy(pending);
            if (!policy.covers(costs().total(row.id()))) {
                throw new RepairFailure(409, "REPAIR_FACTORY_COST_SCOPE_REQUIRED");
            }
            if (original.has("costBasis")
                    && !original.get("costBasis")
                            .equals(
                                    json.readTree(
                                            json.writeValueAsString(
                                                    costs().basis(row.id()))))) {
                throw new RepairFailure(409, "REPAIR_FACTORY_SCOPE_BASIS_CHANGED");
            }
        }
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply createRound(
            Actor actor, long id, long version, UUID key, RepairFactoryInput.RoundCreation input) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        String operation = "FACTORY_ROUND_CREATE:" + id;
        String fingerprint = hash(operation, version, input);
        var prior =
                replay(
                        actor,
                        current,
                        row,
                        operation,
                        key,
                        fingerprint);
        if (prior != null) {
            return prior;
        }
        guard(
                actor,
                current,
                row,
                version,
                input.assetVersion(),
                input.ownershipVersion(),
                input.lockVersion());
        var approved = scope(id, "APPROVED");
        if (approved == null
                || approved.id() != input.scopeId()
                || approved.version() != input.scopeVersion()
                || scope(id, "PENDING") != null
                || factory.active(id) != null
                || !handled(id)
                || outstanding(id)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_ROUND_NOT_AVAILABLE");
        }
        LocalDate today = LocalDate.ofInstant(now(), ZoneId.of(row.timezoneId()));
        if (input.expectedReturnDate().isBefore(today)
                || input.expectedReturnDate().getYear() > 9999) {
            throw new RepairFailure(400, "REPAIR_FACTORY_EXPECTED_DATE_INVALID");
        }
        var identity =
                assets.snapshot(row.assetId(), input.assetVersion(), "UNDER_REPAIR");
        var round = insertRound(id, row, input, identity, current);
        workflowWrites.todo(id, "FACTORY_DISPATCH", "WAREHOUSE_OPERATOR", current.id());
        advance(
                actor,
                current,
                row,
                "FACTORY_ROUND_CREATED",
                input.scopeId(),
                round,
                input,
                Role.WAREHOUSE_OPERATOR);
        return remember(current, operation, key, fingerprint, id, input.scopeId(), round);
    }

    private long insertRound(long id, RepairFactoryHeaderRepository.Header row,
            RepairFactoryInput.RoundCreation input, AssetFactoryRepairPort.Identity identity,
            RequisitionActorContext.Current current) {
        int next =
                Objects.requireNonNull(
                        db.queryForObject(
                                "SELECT COALESCE(MAX(round_number),0)+1 FROM"
                                        + " fams_repair_factory_round WHERE repair_id=?",
                                Integer.class,
                                id));
        db.update(
                "INSERT INTO fams_repair_factory_round(repair_id,asset_id,scope_id,round_number,"
                    + "provider_name,service_contact,service_phone,expected_return_date,fault,original_identity_json,created_by,created_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id,
                row.assetId(),
                input.scopeId(),
                next,
                input.providerName().strip(),
                input.serviceContact().strip(),
                input.servicePhone().strip(),
                input.expectedReturnDate(),
                input.fault().strip(),
                json.writeValueAsString(identity),
                current.id(),
                now());
        long round = lastId();
        return round;
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply cancelRound(
            Actor actor,
            long id,
            long roundId,
            long version,
            UUID key,
            RepairFactoryInput.RoundCancellation input) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        String operation = "FACTORY_CANCEL:" + id + ":" + roundId;
        String fingerprint = hash(operation, version, input);
        var prior =
                replay(
                        actor,
                        current,
                        row,
                        operation,
                        key,
                        fingerprint);
        if (prior != null) {
            return prior;
        }
        guard(
                actor,
                current,
                row,
                version,
                input.assetVersion(),
                input.ownershipVersion(),
                input.lockVersion());
        var round = round(id, roundId);
        roundGuard(actor, current, row, round, input.roundVersion(), "PENDING_DISPATCH");
        assets.snapshot(row.assetId(), input.assetVersion(), "UNDER_REPAIR");
        db.update(
                "UPDATE fams_repair_factory_round SET round_status='CANCELLED',cancel_reason=?,"
                        + "version=version+1 WHERE id=?",
                input.reason().strip(),
                roundId);
        closeTodo(id, "FACTORY_DISPATCH");
        advance(
                actor,
                current,
                row,
                "FACTORY_ROUND_CANCELLED",
                round.scopeId(),
                roundId,
                input,
                Role.WAREHOUSE_OPERATOR);
        return remember(
                current, operation, key, fingerprint, id, round.scopeId(), roundId);
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply dispatch(
            Actor actor,
            long id,
            long roundId,
            long version,
            UUID key,
            RepairFactoryInput.Dispatch input) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        String operation = "FACTORY_DISPATCH:" + id + ":" + roundId;
        String fingerprint = hash(operation, version, input);
        var prior =
                replay(
                        actor,
                        current,
                        row,
                        operation,
                        key,
                        fingerprint);
        if (prior != null) {
            return prior;
        }
        guard(
                actor,
                current,
                row,
                version,
                input.assetVersion(),
                input.ownershipVersion(),
                input.lockVersion());
        var round = round(id, roundId);
        roundGuard(actor, current, row, round, input.roundVersion(), "PENDING_DISPATCH");
        var dispatchScope = verifyDispatch(id, round, input, row, current, roundId);
        var next = dispatchAsset(row, input, round, current, id, roundId);
        db.update(
                "UPDATE fams_repair_factory_round SET"
                    + " round_status='DISPATCHED',dispatched_at=?,dispatched_by=?,dispatch_evidence=?,dispatch_scope_id=?,version=version+1"
                    + " WHERE id=?",
                input.occurredAt(),
                current.id(),
                input.evidence().strip(),
                dispatchScope.id(),
                roundId);
        closeTodo(id, "FACTORY_DISPATCH");
        workflowWrites.todo(id, "FACTORY_RETURN", "WAREHOUSE_OPERATOR", current.id());
        advance(
                actor,
                current,
                row.withAssetVersion(next),
                "FACTORY_ROUND_DISPATCHED",
                round.scopeId(),
                roundId,
                input,
                Role.WAREHOUSE_OPERATOR);
        return remember(
                current, operation, key, fingerprint, id, round.scopeId(), roundId);
    }

    private RepairFactoryScopeRepository.Scope verifyDispatch(long id, RepairFactoryRoundRepository.Round round,
            RepairFactoryInput.Dispatch input, RepairFactoryHeaderRepository.Header row,
            RequisitionActorContext.Current current, long roundId) {
        if (scope(id, "PENDING") != null) {
            throw new RepairFailure(409, "REPAIR_FACTORY_SCOPE_PENDING");
        }
        var dispatchScope = costs().dispatchScope(id, round);
        physicalTime(input.occurredAt(), round.createdAt());
        LocalDate due = round.expectedReturnDate();
        if (due.isBefore(
                LocalDate.ofInstant(
                        input.occurredAt(), ZoneId.of(row.timezoneId())))) {
            throw new RepairFailure(400, "REPAIR_FACTORY_EXPECTED_DATE_INVALID");
        }
        selected(current, id, roundId, input.evidenceIds(), "FACTORY_ACK");
        return dispatchScope;
    }

    private long dispatchAsset(RepairFactoryHeaderRepository.Header row, RepairFactoryInput.Dispatch input,
            RepairFactoryRoundRepository.Round round, RequisitionActorContext.Current current, long id,
            long roundId) {
        long next =
                assets.move(
                        row.assetId(),
                        input.assetVersion(),
                        round.originalIdentityJson(),
                        false,
                        input.observedCode(),
                        input.observedSerial(),
                        null,
                        null,
                        current.id(),
                        id,
                        roundId,
                        input.occurredAt(),
                        now());
        return next;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Long dispatchedLossScrapVersion(long repair, long round, long asset) {
        var rows = db.queryForList("SELECT version FROM fams_repair_factory_round WHERE repair_id=? AND id=?"
                + " AND asset_id=? AND round_status='DISPATCHED' AND received_at IS NULL FOR UPDATE",
                Long.class, repair, round, asset);
        return rows.isEmpty() || originalDestroyed(repair, round) ? null : rows.getFirst();
    }

    public record ScrapEvidence(long roundId, long roundVersion, long replacementId, String method,
            String provider, Instant dispatchedAt, Instant observedAt, long recordedBy, String evidenceIdsJson) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public ScrapEvidence scrapEvidence(Actor actor, long repairId, long roundId, long replacementId,
            long repairVersion, long roundVersion, long assetVersion, long ownershipVersion, long lockVersion) {
        var current = warehouse(actor);
        var row = header(repairId);
        requireOwner(current, row);
        guard(actor, current, row, repairVersion, assetVersion, ownershipVersion, lockVersion);
        var round = round(repairId, roundId);
        roundGuard(actor, current, row, round, roundVersion, "DISPATCHED");
        assets.requireOriginal(assets.snapshot(row.assetId(), assetVersion, "FACTORY_REPAIR"),
                round.originalIdentityJson());
        var proof = replacementScrapEvidence(repairId, roundId, replacementId, row.assetId());
        if (proof == null) {
            throw new RepairFailure(409, "REPAIR_FACTORY_SCRAP_EVIDENCE_CHANGED");
        }
        requireScrapEvidenceObjects(current, repairId, proof);
        return proof;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ScrapEvidence replacementScrapEvidence(long repairId, long roundId, long replacementId, long assetId) {
        var proof = factoryReplacements.lockScrapProof(repairId, roundId, replacementId, assetId);
        return proof == null ? null : new ScrapEvidence(roundId, proof.roundVersion(), replacementId,
                proof.originalDisposition(), proof.provider(), proof.dispatchedAt(), proof.observedAt(),
                proof.recordedBy(), proof.evidenceIdsJson());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void requireScrapEvidenceObjects(Current current, long repairId, ScrapEvidence proof) {
        var ids = new java.util.ArrayList<UUID>();
        json.readTree(proof.evidenceIdsJson()).forEach(node -> ids.add(UUID.fromString(node.asText())));
        selected(current, repairId, proof.roundId(), ids, "REPLACEMENT");
    }

    public record LossSource(long repairId, long roundId, long assetId, long assetVersion,
            long processorAccountId, Instant dispatchedAt) {}

    /** Locks the dispatched source until the caller finishes creating the report. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LossSource lossSource(Actor actor, long repairId, long roundId, long repairVersion,
            long roundVersion, long assetVersion, long ownershipVersion, long lockVersion) {
        var current = warehouse(actor);
        var row = header(repairId);
        requireOwner(current, row);
        guard(actor, current, row, repairVersion, assetVersion, ownershipVersion, lockVersion);
        var round = round(repairId, roundId);
        roundGuard(actor, current, row, round, roundVersion, "DISPATCHED");
        requireOriginalNotDestroyed(repairId, roundId);
        long assetId = row.assetId();
        assets.requireOriginal(assets.snapshot(assetId, assetVersion, "FACTORY_REPAIR"),
                round.originalIdentityJson());
        return new LossSource(repairId, roundId, assetId, assetVersion, current.id(),
                round.dispatchedAt());
    }

    /** Adopts the existing repair lock without changing the round's physical receipt facts. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void handoffToLoss(Actor actor, LossSource source, long reportId, long lockVersion) {
        var current = warehouse(actor);
        var row = header(source.repairId());
        requireOwner(current, row);
        var round = round(source.repairId(), source.roundId());
        if (source.processorAccountId() != current.id()
                || source.assetId() != row.assetId()
                || source.assetVersion() != row.assetVersion()
                || !"DISPATCHED".equals(round.roundStatus())
                || source.assetId() != round.assetId()) {
            throw new RepairFailure(409, "REPAIR_FACTORY_LOSS_SOURCE_CHANGED");
        }
        if (db.update("UPDATE fams_asset_business_lock SET business_type='LOST_REPORT',"
                + "business_id=?,business_item_id=?,lock_version=lock_version+1"
                + " WHERE asset_id=? AND business_type='REPAIR' AND business_id=? AND business_item_id=?"
                + " AND lock_version=? AND released_at IS NULL", reportId, reportId, source.assetId(),
                source.repairId(), source.repairId(), lockVersion) != 1) {
            throw new RepairFailure(409, "REPAIR_FACTORY_LOCK_CHANGED");
        }
        closeTodo(source.repairId(), "FACTORY_RETURN");
        advance(actor, current, row, "FACTORY_LOSS_HANDED_OFF", round.scopeId(),
                source.roundId(), Map.of("reportId", Long.toString(reportId)), Role.WAREHOUSE_OPERATOR);
    }

    /** Restores a rejected or withdrawn initial report to the original repair queue. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreFromLoss(Actor actor, long repairId, long roundId, long assetId, long reportId) {
        var current = reader(actor);
        var row = header(repairId);
        restoreLossLock(actor, current, row, roundId, assetId, reportId, reportId,
                row.assetVersion(), "FACTORY_LOSS_RETURNED");
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void resumeAfterLoss(Actor actor, long repairId, long roundId, long assetId,
            long reportId, long lossItemId, long assetVersion) {
        var current = warehouse(actor);
        var row = header(repairId);
        requireOwner(current, row);
        restoreLossLock(actor, current, row, roundId, assetId, reportId, lossItemId,
                assetVersion, "FACTORY_LOSS_RECOVERED");
    }

    private void restoreLossLock(Actor actor, Current current, Header row, long roundId,
            long assetId, long reportId, long lossItemId, long assetVersion, String action) {
        long repairId = row.id();
        var round = round(repairId, roundId);
        if (!"WAREHOUSE_PROCESSING".equals(row.repairStatus())
                || row.assetId() != assetId
                || round.assetId() != assetId
                || !"DISPATCHED".equals(round.roundStatus())) {
            throw new RepairFailure(409, "REPAIR_FACTORY_LOSS_SOURCE_CHANGED");
        }
        assets.requireOriginal(assets.snapshot(assetId, assetVersion, "FACTORY_REPAIR"),
                round.originalIdentityJson());
        if (db.update("UPDATE fams_asset_business_lock SET business_type='REPAIR',"
                + "business_id=?,business_item_id=?,lock_version=lock_version+1"
                + " WHERE asset_id=? AND business_type='LOST_REPORT' AND business_id=? AND business_item_id=?"
                + " AND released_at IS NULL", repairId, repairId, assetId, reportId, lossItemId) != 1) {
            throw new RepairFailure(409, "REPAIR_FACTORY_LOCK_CHANGED");
        }
        workflowWrites.todo(repairId, "FACTORY_RETURN", "WAREHOUSE_OPERATOR", row.processorAccountId());
        Role role = current.has(Role.ASSET_ADMIN) ? Role.ASSET_ADMIN : Role.WAREHOUSE_OPERATOR;
        advance(actor, current, row.withAssetVersion(assetVersion), action, round.scopeId(), roundId,
                Map.of("reportId", Long.toString(reportId)), role);
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply receive(
            Actor actor,
            long id,
            long roundId,
            long version,
            UUID key,
            RepairFactoryInput.OriginalReceipt input) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        String operation = "FACTORY_RECEIVE:" + id + ":" + roundId;
        String fingerprint = hash(operation, version, input);
        var prior =
                replay(
                        actor,
                        current,
                        row,
                        operation,
                        key,
                        fingerprint);
        if (prior != null) {
            return prior;
        }
        guard(
                actor,
                current,
                row,
                version,
                input.assetVersion(),
                input.ownershipVersion(),
                input.lockVersion());
        var round = round(id, roundId);
        roundGuard(actor, current, row, round, input.roundVersion(), "DISPATCHED");
        requireOriginalNotDestroyed(id, roundId);
        var actualCost = verifyReceiptCost(input, round, current);
        physicalTime(input.occurredAt(), round.dispatchedAt());
        selected(current, id, roundId, input.evidenceIds(), "RECEIPT");
        var next = receiveAsset(row, input, round, current, id, roundId);
        db.update(
                "UPDATE fams_repair_factory_round SET"
                    + " round_status='RECEIVED',received_at=?,received_by=?,"
                    + "receive_location_id=?,receive_location_version=?,condition_result=?,treatment_result=?,actual_cost=?,version=version+1"
                    + " WHERE id=?",
                input.occurredAt(),
                current.id(),
                input.actualLocationId(),
                input.locationVersion(),
                input.conditionResult(),
                input.treatmentResult().strip(),
                actualCost,
                roundId);
        syncCostTodo(row);
        closeTodo(id, "FACTORY_RETURN");
        advance(
                actor,
                current,
                row.withAssetVersion(next),
                "FACTORY_ROUND_RECEIVED",
                round.scopeId(),
                roundId,
                input,
                Role.WAREHOUSE_OPERATOR);
        return remember(
                current, operation, key, fingerprint, id, round.scopeId(), roundId);
    }

    private BigDecimal verifyReceiptCost(RepairFactoryInput.OriginalReceipt input,
            RepairFactoryRoundRepository.Round round, RequisitionActorContext.Current current) {
        if (!input.originalPhysicalIdentityChecked()
                || !List.of("RESTORED", "STILL_FAULTY").contains(input.conditionResult())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_ORIGINAL_RECEIPT_REQUIRED");
        }
        BigDecimal actualCost =
                input.actualCost() == null
                        ? null
                        : RepairFactoryCostPolicy.amount(input.actualCost());
        BigDecimal recordedCost = round.actualCost();
        if (!costAccess.mayRead(current)) {
            if (actualCost != null || !Boolean.TRUE.equals(input.costUnassessed())) {
                throw new RepairFailure(403, "REPAIR_FACTORY_COST_PERMISSION_REQUIRED");
            }
            // Physical custody can change without changing a previously assessed amount.
            actualCost = recordedCost;
        } else {
            verifyAssessedCost(actualCost, input, recordedCost);
        }
        return actualCost;
    }

    private static void verifyAssessedCost(BigDecimal actualCost, RepairFactoryInput.OriginalReceipt input,
            BigDecimal recordedCost) {
        if (actualCost == null && !Boolean.TRUE.equals(input.costUnassessed())
                || actualCost != null && Boolean.TRUE.equals(input.costUnassessed())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_COST_ASSESSMENT_REQUIRED");
        }
        if (recordedCost != null && (actualCost == null || recordedCost.compareTo(actualCost) != 0)
                || actualCost != null && actualCost.signum() > 0 && recordedCost == null) {
            throw new RepairFailure(409, "REPAIR_FACTORY_COST_SCOPE_REQUIRED");
        }
    }

    private long receiveAsset(RepairFactoryHeaderRepository.Header row, RepairFactoryInput.OriginalReceipt input,
            RepairFactoryRoundRepository.Round round, RequisitionActorContext.Current current, long id,
            long roundId) {
        long next =
                assets.move(
                        row.assetId(),
                        input.assetVersion(),
                        round.originalIdentityJson(),
                        true,
                        input.observedCode(),
                        input.observedSerial(),
                        input.actualLocationId(),
                        input.locationVersion(),
                        current.id(),
                        id,
                        roundId,
                        input.occurredAt(),
                        now());
        return next;
    }

    private boolean originalDestroyed(long repairId, long roundId) {
        return factoryReplacements.lockDestroyedOriginal(repairId, roundId);
    }

    private void requireOriginalNotDestroyed(long repairId, long roundId) {
        if (originalDestroyed(repairId, roundId)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_ORIGINAL_ALREADY_DESTROYED");
        }
    }

    private boolean replacementPhase(long id, RepairFactoryRoundRepository.Round round) {
        if (!List.of("DISPATCHED", "RECEIVED").contains(round.roundStatus())
                || originalDestroyed(id, round.id())
                || factoryReplacements.existsForRound(round.id())) {
            return false;
        }
        return Objects.equals(factoryRounds.lockLatestId(id), round.id());
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReplacementsPage replacements(Actor actor, long id, long roundId) {
        var current = reader(actor);
        var row = header(id);
        readable(current, row);
        var round = round(id, roundId);
        var items = factoryReplacements.list(id, roundId);
        boolean processing = owner(current, row) && "WAREHOUSE_PROCESSING".equals(row.repairStatus());
        return new RepairViews.FactoryReplacementsPage(
                items.stream().map(item -> replacementView(actor, item)).toList(),
                processing && replacementPhase(id, round),
                processing && "DISPATCHED".equals(round.roundStatus())
                        && lockVersion(row) != null
                        && items.stream().anyMatch(item -> List.of("FACTORY_RETAINED", "FACTORY_DESTROYED")
                                .contains(item.originalDisposition())));
    }

    private RepairViews.FactoryReplacementRow replacementView(
            Actor actor, RepairFactoryReplacementRepository.Replacement item) {
        var inbound = replacementInbound.context(actor, item.sourceId());
        return RepairViews.factoryReplacement(json, item, inbound);
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply recordReplacement(Actor actor, long id, long roundId, long version,
            UUID key, RepairFactoryInput.ReplacementFact input) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        String operation = "FACTORY_REPLACEMENT:" + id + ":" + roundId;
        String fingerprint = hash(operation, version, input);
        var prior =
                replay(
                        actor,
                        current,
                        row,
                        operation,
                        key,
                        fingerprint);
        if (prior != null) { return prior; }
        if (!Boolean.TRUE.equals(input.replacementPhysicalIdentityChecked())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_REPLACEMENT_IDENTITY_REQUIRED");
        }
        guard(actor, current, row, version, input.assetVersion(), input.ownershipVersion(), input.lockVersion());
        var round = round(id, roundId);
        if (round.version() != input.roundVersion() || !replacementPhase(id, round)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_REPLACEMENT_PHASE_INVALID");
        }
        if (!List.of("FACTORY_RETAINED", "FACTORY_DESTROYED", "CONTINUES_REPAIR")
                    .contains(input.originalDisposition())
                || "RECEIVED".equals(round.roundStatus())
                    && !"CONTINUES_REPAIR".equals(input.originalDisposition())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_REPLACEMENT_DISPOSITION_INVALID");
        }
        physicalTime(input.observedAt(), round.dispatchedAt());
        if (input.observedAt().isAfter(now())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_REPLACEMENT_TIME_INVALID");
        }
        selected(current, id, roundId, input.evidenceIds(), "REPLACEMENT");
        UUID source = UUID.randomUUID();
        var created = replacements.create(actor, source, row.assetId(), input.assetVersion(),
                id, roundId, input.newAsset());
        long asset = Long.parseLong(created.id());
        var inbound = replacementInbound.create(actor, source, row.assetId(), asset,
                created.version(), id, roundId, input.businessDate(),
                input.warehouseId(), input.warehouseVersion(), input.locationId(), input.locationVersion());
        long replacement = factoryReplacements.insert(new RepairFactoryReplacementRepository.ReplacementWrite(
                source, id, roundId, row.assetId(), asset, inbound.id(), input.originalDisposition(),
                input.observedAt(), json.writeValueAsString(input.evidenceIds()), json.writeValueAsString(input),
                current.id(), now()));
        db.update("UPDATE fams_repair_factory_round SET version=version+1 WHERE id=?", roundId);
        advance(actor, current, row, "FACTORY_REPLACEMENT_RECORDED", round.scopeId(), roundId,
                Map.of("replacementId", Long.toString(replacement),
                        "originalDisposition", input.originalDisposition()), Role.WAREHOUSE_OPERATOR);
        var result =
                reply(
                        header(id),
                        round.scopeId(),
                        roundId,
                        null,
                        Long.toString(replacement),
                        source.toString(),
                        created.id(),
                        inbound.id(),
                        null);
        workflowWrites.receipt(current, operation, key, fingerprint, id, result);
        return visibleReply(current, result);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryPartsPage parts(
            Actor actor, long id, long roundId, int page, int size) {
        var current = reader(actor);
        var row = header(id);
        readable(current, row);
        var round = round(id, roundId);
        var views = facts.parts(id, roundId, size, (page - 1L) * size).stream()
                .map(item -> RepairViews.factoryPart(json, item)).toList();
        return new RepairViews.FactoryPartsPage(
                page,
                size,
                Objects.requireNonNull(facts.partsCount(id, roundId), "PARTS_COUNT_MISSING"),
                views,
                owner(current, row)
                        && "WAREHOUSE_PROCESSING".equals(row.repairStatus())
                        && partsPhase(id, round));
    }

    private boolean partsPhase(long id, RepairFactoryRoundRepository.Round round) {
        if (!"RECEIVED".equals(round.roundStatus())
                || factory.active(id) != null
                || !db.queryForList(
                                "SELECT id FROM fams_repair_return_handover WHERE repair_id=? AND"
                                        + " handover_status IN ('WAITING_RECEIPT','REFUSED') FOR"
                                        + " UPDATE",
                                Long.class, id)
                        .isEmpty()
                || db.queryForList(
                                "SELECT repair_id FROM fams_repair_physical_handling"
                                        + " WHERE repair_id=? FOR UPDATE",
                                Long.class, id)
                        .isEmpty()) {
            return false;
        }
        var latest =
                db.queryForList(
                        "SELECT id FROM fams_repair_factory_round WHERE repair_id=? AND"
                                + " round_status='RECEIVED' ORDER BY id DESC LIMIT 1 FOR UPDATE",
                        Long.class, id);
        return !latest.isEmpty() && round.id() == latest.getFirst();
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply recordParts(
            Actor actor,
            long id,
            long roundId,
            long version,
            UUID key,
            RepairFactoryInput.PartsFact input) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        String operation = "FACTORY_PARTS:" + id + ":" + roundId;
        String fingerprint = hash(operation, version, input);
        var prior =
                replay(
                        actor,
                        current,
                        row,
                        operation,
                        key,
                        fingerprint);
        if (prior != null) {
            return prior;
        }
        guard(
                actor,
                current,
                row,
                version,
                input.assetVersion(),
                input.ownershipVersion(),
                input.lockVersion());
        var round = round(id, roundId);
        roundGuard(actor, current, row, round, input.roundVersion(), "RECEIVED");
        if (!partsPhase(id, round)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_PARTS_PHASE_INVALID");
        }
        var part = verifiedPartDetails(input);
        verifyPartObservation(round, id, input, current, roundId);
        var recorded = insertPartsChange(id, roundId, row, input, current, part);
        long next =
                assets.recordPartsObservation(
                        row.assetId(),
                        input.assetVersion(),
                        round.originalIdentityJson(),
                        input.observedCode(),
                        input.observedSerial(),
                        current.id(),
                        id,
                        roundId,
                        recorded.change(),
                        input.observedAt(),
                        recorded.recordedAt());
        db.update("UPDATE fams_repair_factory_round SET version=version+1 WHERE id=?", roundId);
        advance(
                actor,
                current,
                row.withAssetVersion(next),
                "FACTORY_PARTS_OBSERVED",
                round.scopeId(),
                roundId,
                Map.of("input", input, "partsChangeId", Long.toString(recorded.change())),
                Role.WAREHOUSE_OPERATOR);
        var result =
                reply(
                        header(id),
                        round.scopeId(),
                        roundId,
                        Long.toString(recorded.change()),
                        null,
                        null,
                        null,
                        null,
                        null);
        workflowWrites.receipt(current, operation, key, fingerprint, id, result);
        return visibleReply(current, result);
    }

    private record PartDetails(String before, String after, String name) { }

    private PartDetails verifiedPartDetails(RepairFactoryInput.PartsFact input) {
        if (!Boolean.TRUE.equals(input.originalPhysicalIdentityChecked())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_ORIGINAL_RECEIPT_REQUIRED");
        }
        String before = input.beforeInfo().strip();
        String after = input.afterInfo().strip();
        String name = input.partName().strip();
        if (before.equals(after)) {
            throw new RepairFailure(400, "REPAIR_FACTORY_PARTS_CHANGE_REQUIRED");
        }
        return new PartDetails(before, after, name);
    }

    private void verifyPartObservation(RepairFactoryRoundRepository.Round round, long id,
            RepairFactoryInput.PartsFact input, RequisitionActorContext.Current current, long roundId) {
        Instant earliest = round.receivedAt();
        var recollected =
                db.queryForList(
                        "SELECT r.occurred_at FROM fams_repair_return_recollection r JOIN"
                                + " fams_repair_return_handover h ON h.id=r.handover_id WHERE"
                                + " h.repair_id=? ORDER BY r.occurred_at DESC LIMIT 1 FOR UPDATE",
                        LocalDateTime.class,
                        id);
        if (!recollected.isEmpty()) {
            var lastRecollection = recollected.getFirst().toInstant(ZoneOffset.UTC);
            if (lastRecollection.isAfter(earliest)) {
                earliest = lastRecollection;
            }
        }
        physicalTime(input.observedAt(), earliest);
        if (input.observedAt().isAfter(now())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_PARTS_TIME_INVALID");
        }
        selected(current, id, roundId, input.evidenceIds(), "PARTS_CHANGE");
    }

    private record RecordedParts(long change, Instant recordedAt) { }

    private RecordedParts insertPartsChange(long id, long roundId, RepairFactoryHeaderRepository.Header row,
            RepairFactoryInput.PartsFact input, RequisitionActorContext.Current current, PartDetails part) {
        Instant recordedAt = now();
        db.update(
                "INSERT INTO fams_repair_factory_parts_change(repair_id,round_id,asset_id,"
                        + "part_name,before_info,after_info,observed_at,evidence_ids_json,"
                        + "snapshot_json,recorded_by,recorded_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id,
                roundId,
                row.assetId(),
                part.name(),
                part.before(),
                part.after(),
                input.observedAt(),
                json.writeValueAsString(input.evidenceIds()),
                json.writeValueAsString(input),
                current.id(),
                recordedAt);
        long change =
                Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
        return new RecordedParts(change, recordedAt);
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply recordQuote(
            Actor actor,
            long id,
            long roundId,
            long version,
            UUID key,
            RepairFactoryInput.MoneyFact input) {
        return recordMoney(actor, id, roundId, version, key, input, false);
    }

    @Transactional(
            isolation = Isolation.REPEATABLE_READ,
            rollbackFor = Exception.class,
            noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply recordCost(
            Actor actor,
            long id,
            long roundId,
            long version,
            UUID key,
            RepairFactoryInput.MoneyFact input) {
        return recordMoney(actor, id, roundId, version, key, input, true);
    }

    private RepairViews.FactoryReply recordMoney(
            Actor actor,
            long id,
            long roundId,
            long version,
            UUID key,
            RepairFactoryInput.MoneyFact input,
            boolean actual) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        requireCost(current);
        String operation = (actual ? "FACTORY_COST:" : "FACTORY_QUOTE:") + id + ":" + roundId;
        String fingerprint = hash(operation, version, input);
        var prior =
                replay(
                        actor,
                        current,
                        row,
                        operation,
                        key,
                        fingerprint);
        if (prior != null) {
            return prior;
        }
        if (!Boolean.TRUE.equals(input.finalAmountChecked())) {
            throw new RepairFailure(400, "REPAIR_FACTORY_COST_ASSESSMENT_REQUIRED");
        }
        guard(
                actor,
                current,
                row,
                version,
                input.assetVersion(),
                input.ownershipVersion(),
                input.lockVersion());
        var round = round(id, roundId);
        if (round.version() != input.roundVersion()) {
            conflict(actor, current, row, "REPAIR_FACTORY_ROUND_CHANGED");
        }
        if (round.actualCost() != null) {
            throw new RepairFailure(409, "REPAIR_FACTORY_FINAL_COST_ALREADY_RECORDED");
        }
        var amount = RepairFactoryCostPolicy.amount(input.amount());
        if (!actual || amount.signum() > 0) {
            if (input.evidenceIds().isEmpty()) {
                throw new RepairFailure(400, "REPAIR_FACTORY_COST_ORIGINAL_REQUIRED");
            }
            selected(current, id, roundId, input.evidenceIds(), actual ? "COST_RECEIPT" : "QUOTE");
        } else if (!input.evidenceIds().isEmpty()) {
            selected(current, id, roundId, input.evidenceIds(), "COST_RECEIPT");
        }
        var frozen = storeMoney(input, id, actual, roundId, amount, current);
        syncCostTodo(row);
        advance(
                actor,
                current,
                row,
                actual ? "FACTORY_COST_RECORDED" : "FACTORY_QUOTE_RECORDED",
                round.scopeId(),
                roundId,
                frozen,
                Role.WAREHOUSE_OPERATOR);
        return remember(
                current, operation, key, fingerprint, id, round.scopeId(), roundId);
    }

    private LinkedHashMap<String, Object> storeMoney(RepairFactoryInput.MoneyFact input, long id, boolean actual,
            long roundId, BigDecimal amount, RequisitionActorContext.Current current) {
        var frozen = new LinkedHashMap<String, Object>();
        frozen.put("input", input);
        // Historical cost snapshots distinguish a missing authorization (JSON null) from an empty object.
        frozen.put("authorization", RepairViews.factoryAuthorization(json, costs().approved(id)).orElse(null));
        frozen.put("previousCostBasis", costs().basis(id));
        if (actual) {
            db.update(
                    "INSERT INTO"
                        + " fams_repair_factory_cost(round_id,amount,evidence_ids_json,snapshot_json,recorded_by,recorded_at)"
                        + " VALUES (?,?,?,?,?,?)",
                    roundId,
                    amount,
                    json.writeValueAsString(input.evidenceIds()),
                    json.writeValueAsString(frozen),
                    current.id(),
                    now());
            db.update(
                    "UPDATE fams_repair_factory_round SET actual_cost=?,version=version+1 WHERE"
                            + " id=?",
                    amount,
                    roundId);
        } else {
            db.update(
                    "INSERT INTO"
                        + " fams_repair_factory_quote(round_id,amount,evidence_ids_json,snapshot_json,created_by,created_at)"
                        + " VALUES (?,?,?,?,?,?)",
                    roundId,
                    amount,
                    json.writeValueAsString(input.evidenceIds()),
                    json.writeValueAsString(frozen),
                    current.id(),
                    now());
            db.update("UPDATE fams_repair_factory_round SET version=version+1 WHERE id=?", roundId);
        }
        return frozen;
    }

    private RepairFactoryCosts costs() {
        return new RepairFactoryCosts(db, scopes);
    }

    private void syncCostTodo(Header row) {
        long id = row.id();
        closeTodo(id, "FACTORY_COST_FOLLOWUP");
        if (costs().blocked(id)) {
            workflowWrites.todo(
                    id,
                    "FACTORY_COST_FOLLOWUP",
                    "WAREHOUSE_OPERATOR",
                    row.processorAccountId());
        }
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, noRollbackFor = RepairConflict.class)
    public Current evidenceAccess(Actor actor, long id, long roundId, UUID object) {
        var current = reader(actor);
        readable(current, header(id));
        round(id, roundId);
        var purposes = db.queryForList("""
                SELECT purpose FROM fams_repair_factory_evidence
                WHERE repair_id=? AND round_id=? AND object_id=?
                """, String.class, id, roundId, object.toString());
        if (purposes.isEmpty()) {
            throw new RepairFailure(404, "REPAIR_FACTORY_EVIDENCE_NOT_FOUND");
        }
        if (purposes.stream().anyMatch(RepairFactoryRedaction::financial)) {
            requireCost(current);
        }
        return current;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, noRollbackFor = RepairConflict.class)
    public void uploader(Actor actor, long id, long roundId) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        round(id, roundId);
        // Phase checks follow permanent replay inside registration, after bytes are fingerprinted.
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = RepairConflict.class)
    public RepairViews.FactoryReply registerEvidence(
            Actor actor,
            long id,
            long roundId,
            long version,
            long roundVersion,
            UUID key,
            long assetVersion,
            long ownershipVersion,
            long lockVersion,
            String purpose,
            String filename,
            AttachmentIntake.QuarantinedAttachment attachment) {
        var current = warehouse(actor);
        var row = header(id);
        requireOwner(current, row);
        if (RepairFactoryRedaction.financial(purpose)) {
            requireCost(current);
        }
        String operation = "FACTORY_EVIDENCE:" + id + ":" + roundId;
        var metadata = evidenceMetadata(roundVersion, assetVersion, ownershipVersion, lockVersion, purpose,
                filename, attachment);
        String fingerprint = hash(operation, version, metadata);
        var prior =
                replay(
                        actor,
                        current,
                        row,
                        operation,
                        key,
                        fingerprint);
        if (prior != null) {
            return prior;
        }
        guard(actor, current, row, version, assetVersion, ownershipVersion, lockVersion);
        var round = round(id, roundId);
        if (round.version() != roundVersion) {
            conflict(actor, current, row, "REPAIR_FACTORY_ROUND_CHANGED");
        }
        requireEvidencePhase(purpose, id, round, attachment);
        storeFactoryEvidence(roundId, roundVersion, current, filename, attachment, id, purpose);
        advance(
                actor,
                current,
                row,
                "FACTORY_EVIDENCE_ADDED",
                round.scopeId(),
                roundId,
                metadata,
                Role.WAREHOUSE_OPERATOR);
        var result =
                reply(
                        header(id),
                        round.scopeId(),
                        roundId,
                        null,
                        null,
                        null,
                        null,
                        null,
                        attachment.file().id().toString());
        workflowWrites.receipt(current, operation, key, fingerprint, id, result);
        return visibleReply(current, result);
    }

    private LinkedHashMap<String, Object> evidenceMetadata(long roundVersion, long assetVersion,
            long ownershipVersion, long lockVersion, String purpose, String filename,
            AttachmentIntake.QuarantinedAttachment attachment) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("roundVersion", roundVersion);
        metadata.put("assetVersion", assetVersion);
        metadata.put("ownershipVersion", ownershipVersion);
        metadata.put("lockVersion", lockVersion);
        metadata.put("purpose", purpose);
        metadata.put("filename", filename);
        metadata.put("sha256", attachment.file().sha256());
        metadata.put("mime", attachment.format().mime());
        metadata.put("size", attachment.file().size());
        return metadata;
    }

    private void requireEvidencePhase(String purpose, long id, RepairFactoryRoundRepository.Round round,
            AttachmentIntake.QuarantinedAttachment attachment) {
        boolean financial = RepairFactoryRedaction.financial(purpose);
        boolean parts = "PARTS_CHANGE".equals(purpose);
        boolean replacement = "REPLACEMENT".equals(purpose);
        if (replacement && !replacementPhase(id, round)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_REPLACEMENT_PHASE_INVALID");
        }
        if (parts && !partsPhase(id, round)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_PARTS_PHASE_INVALID");
        }
        if (!financial
                && !parts
                && !replacement
                && (!List.of("PENDING_DISPATCH", "DISPATCHED").contains(round.roundStatus())
                        || !List.of("FAULT", "FACTORY_ACK", "RECEIPT").contains(purpose)
                        || "RECEIPT".equals(purpose)
                                && !"DISPATCHED".equals(round.roundStatus()))) {
            throw new RepairFailure(409, "REPAIR_FACTORY_EVIDENCE_PHASE_INVALID");
        }
        if (attachment.scanResult() == MalwareScanner.Result.UNAVAILABLE) {
            throw new RepairFailure(503, "REPAIR_FACTORY_SCAN_UNAVAILABLE");
        }
        if (attachment.scanResult() != MalwareScanner.Result.CLEAN) {
            throw new RepairFailure(422, "REPAIR_FACTORY_EVIDENCE_REJECTED");
        }
    }

    private void storeFactoryEvidence(long roundId, long roundVersion, RequisitionActorContext.Current current,
            String filename, AttachmentIntake.QuarantinedAttachment attachment, long id, String purpose) {
        var registry = attachments.getIfAvailable();
        if (registry == null) {
            throw new RepairFailure(503, "REPAIR_FACTORY_EVIDENCE_UNAVAILABLE");
        }
        registry.register(
                "REPAIR_FACTORY", roundId, roundVersion, current.id(), filename, attachment);
        db.update(
                "INSERT INTO fams_repair_factory_evidence(object_id,repair_id,round_id,purpose,"
                        + "content_sha256,uploader_account_id,recorded_at) VALUES (?,?,?,?,?,?,?)",
                attachment.file().id().toString(),
                id,
                roundId,
                purpose,
                attachment.file().sha256(),
                current.id(),
                now());
        db.update("UPDATE fams_repair_factory_round SET version=version+1 WHERE id=?", roundId);
    }

    private Current reader(Actor actor) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN) && !current.has(Role.WAREHOUSE_OPERATOR)) {
            throw new RepairFailure(403, "REPAIR_FACTORY_PRIVATE_ACCESS_REQUIRED");
        }
        return current;
    }

    private Current warehouse(Actor actor) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.WAREHOUSE_OPERATOR)) {
            throw new RepairFailure(403, "REPAIR_FACTORY_WAREHOUSE_REQUIRED");
        }
        return current;
    }

    private boolean owner(Current actor, Header row) {
        return actor.has(Role.WAREHOUSE_OPERATOR)
                && row.processorAccountId() != null
                && actor.id() == row.processorAccountId();
    }

    private void requireOwner(Current current, Header row) {
        if (!owner(current, row)) {
            throw new RepairFailure(403, "REPAIR_FACTORY_NOT_PROCESSOR");
        }
    }

    private void readable(Current current, Header row) {
        if (!current.has(Role.ASSET_ADMIN) && !owner(current, row)) {
            throw new RepairFailure(403, "REPAIR_FACTORY_PRIVATE_ACCESS_REQUIRED");
        }
    }

    private Header header(long id) {
        var row = headers.lock(id);
        if (row == null) {
            throw new RepairFailure(404, "REPAIR_NOT_FOUND");
        }
        return row;
    }

    private RepairFactoryRoundRepository.Round round(long repair, long id) {
        var round = factoryRounds.lock(repair, id);
        if (round == null) {
            throw new RepairFailure(404, "REPAIR_FACTORY_ROUND_NOT_FOUND");
        }
        return round;
    }

    private RepairFactoryScopeRepository.Scope scope(long repair, String status) {
        return scopes.lockLatest(repair, status);
    }

    private void processing(Actor actor, Current current, Header row, long version) {
        if (row.version() != version
                || !"WAREHOUSE_PROCESSING".equals(row.repairStatus())
                || row.approvalSnapshotJson() == null
                || row.acceptedAt() == null) {
            conflict(actor, current, row, "REPAIR_FACTORY_VERSION_CONFLICT");
        }
    }

    private void guard(
            Actor actor,
            Current current,
            Header row,
            long version,
            long assetVersion,
            long ownershipVersion,
            long lockVersion) {
        processing(actor, current, row, version);
        if (row.assetVersion() != assetVersion
                || row.ownershipVersion() != ownershipVersion) {
            conflict(actor, current, row, "REPAIR_FACTORY_OWNERSHIP_OR_ASSET_CHANGED");
        }
        lock(row, lockVersion);
    }

    private void lock(Header row, long expected) {
        var locks = headers.lockVersions(row.assetId(), row.id());
        if (locks.size() != 1 || locks.getFirst() != expected) {
            throw new RepairFailure(409, "REPAIR_FACTORY_LOCK_CHANGED");
        }
    }

    private void roundGuard(
            Actor actor,
            Current current,
            Header row,
            RepairFactoryRoundRepository.Round round,
            long version,
            String status) {
        if (round.version() != version
                || !status.equals(round.roundStatus())
                || round.assetId() != row.assetId()) {
            conflict(actor, current, row, "REPAIR_FACTORY_ROUND_CHANGED");
        }
    }

    private Map<String, Object> basis(Header row, long lockVersion) {
        var result = new LinkedHashMap<String, Object>();
        result.put("repairId", Long.toString(row.id()));
        result.put("requestVersion", row.version());
        result.put("assetVersion", row.assetVersion());
        result.put("ownershipVersion", row.ownershipVersion());
        result.put("processorAccountId", row.processorAccountId());
        result.put("lockVersion", lockVersion);
        result.put(
                "asset",
                assets.snapshot(
                        row.assetId(),
                        row.assetVersion(),
                        factory.dispatchedIdentity(row.id(), row.assetId(), row.assetVersion()) ? "FACTORY_REPAIR" : "UNDER_REPAIR"));
        return result;
    }

    private boolean handled(long id) {
        return !db.queryForList(
                        "SELECT repair_id FROM fams_repair_physical_handling WHERE repair_id=?", Long.class, id)
                .isEmpty();
    }

    private boolean outstanding(long id) {
        return !db.queryForList(
                        "SELECT id FROM fams_repair_return_handover WHERE repair_id=?"
                                + " AND handover_status IN ('WAITING_RECEIPT','REFUSED')",
                        Long.class, id)
                .isEmpty();
    }

    private void selected(
            Current current, long repair, long round, List<UUID> objects, String purpose) {
        var port = evidence.getIfAvailable();
        if (port == null) {
            throw new RepairFailure(503, "REPAIR_FACTORY_EVIDENCE_UNAVAILABLE");
        }
        if (objects.isEmpty() || objects.stream().distinct().count() != objects.size()) {
            throw new RepairFailure(400, "REPAIR_FACTORY_EVIDENCE_REQUIRED");
        }
        for (var object : objects) {
            var rows =
                    db.queryForList(
                            "SELECT uploader_account_id FROM fams_repair_factory_evidence WHERE"
                                    + " repair_id=? AND round_id=? AND object_id=? AND purpose=?",
                            Long.class,
                            repair,
                            round,
                            object.toString(),
                            purpose);
            if (rows.size() != 1
                    || !port.clean(
                            "REPAIR_FACTORY",
                            round,
                            rows.getFirst(),
                            object)) {
                throw new RepairFailure(409, "REPAIR_FACTORY_EVIDENCE_CHANGED");
            }
        }
    }

    private void physicalTime(Instant actual, Instant earliest) {
        if (!actual.equals(actual.truncatedTo(ChronoUnit.MILLIS))
                || actual.isBefore(earliest)
                || actual.isAfter(clock.instant().plusSeconds(2))) {
            throw new RepairFailure(400, "REPAIR_FACTORY_PHYSICAL_TIME_INVALID");
        }
    }

    private void requireCost(Current current) {
        if (!costAccess.mayRead(current)) {
            throw new RepairFailure(403, "REPAIR_FACTORY_COST_PERMISSION_REQUIRED");
        }
    }

    private RepairViews.FactoryReply visibleReply(Current current, RepairViews.FactoryReply result) {
        return costAccess.mayRead(current) ? result : RepairFactoryRedaction.reply(result);
    }

    private RepairViews.FactoryReply replay(
            Actor actor,
            Current current,
            Header row,
            String operation,
            UUID key,
            String fingerprint) {
        var receipt = repairsRead.lockedReceipt(current.id(), operation, key);
        if (receipt == null) {
            return null;
        }
        if (receipt.repairId() != row.id() || !fingerprint.equals(receipt.payloadSha256())) {
            conflict(actor, current, row, "REPAIR_FACTORY_IDEMPOTENCY_CONFLICT");
        }
        return visibleReply(current, json.readValue(receipt.responseJson(), RepairViews.FactoryReply.class));
    }

    private RepairViews.FactoryReply remember(
            Current current,
            String operation,
            UUID key,
            String fingerprint,
            long id,
            Long scope,
            Long round) {
        var result = reply(header(id), scope, round);
        workflowWrites.receipt(current, operation, key, fingerprint, id, result);
        return visibleReply(current, result);
    }

    private void advance(
            Actor actor,
            Current current,
            Header row,
            String action,
            Long scope,
            Long round,
            Object detail,
            Role role) {
        long version = row.version();
        if (db.update(
                        "UPDATE fams_repair_request SET"
                                + " version=version+1,asset_version=?,updated_at=? WHERE id=? AND"
                                + " version=?",
                        row.assetVersion(),
                        now(),
                        row.id(),
                        version)
                != 1) {
            throw new RepairFailure(409, "REPAIR_FACTORY_VERSION_CONFLICT");
        }
        audit(actor, current, row.id(), version, action, scope, round, version + 1, detail, role);
    }

    private void audit(
            Actor actor,
            Current current,
            long repairId,
            long before,
            String action,
            Long scope,
            Long round,
            long after,
            Object detail,
            Role role) {
        String privateBody = json.writeValueAsString(detail);
        db.update(
                "INSERT INTO"
                    + " fams_repair_factory_event(repair_id,scope_id,round_id,action,before_version,"
                    + "after_version,actor_account_id,actor_username,actor_role,detail_json,recorded_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                repairId,
                scope,
                round,
                action,
                before,
                after,
                current.id(),
                current.username(),
                role.name(),
                privateBody,
                now());
        var publicDetail = new LinkedHashMap<String, Object>();
        publicDetail.put("scopeId", scope == null ? null : scope.toString());
        publicDetail.put("roundId", round == null ? null : round.toString());
        db.update(
                "INSERT INTO"
                    + " fams_repair_event(repair_id,action,before_version,after_version,actor_account_id,actor_username,actor_role,detail_json,occurred_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?)",
                repairId,
                "FACTORY_COST_RECORDED".equals(action) || "FACTORY_QUOTE_RECORDED".equals(action)
                        ? "REPAIR_FACTORY_FOLLOWUP_RECORDED"
                        : "REPAIR_" + action,
                before,
                after,
                current.id(),
                current.username(),
                role.name(),
                json.writeValueAsString(publicDetail),
                now());
        db.update(
                "INSERT INTO"
                    + " fams_audit_event(request_id,actor_account_id,actor_role,action,resource_type,resource_id,before_version,after_version,occurred_at,detail_json)"
                    + " VALUES (?,?,?,?,'REPAIR_FACTORY',?,?,?,?,?)",
                actor.requestId().toString(),
                current.id(),
                role.name(),
                action,
                repairId,
                before,
                after,
                now(),
                privateBody);
    }

    private void conflict(Actor actor, Current current, Header row, String code) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("version", Long.toString(row.version()));
        fields.put("result", row.repairStatus());
        fields.put(
                "readOnlyUrl",
                (actor.miniToken() == null ? "/repairs/" : "/api/v1/mini/repairs/")
                        + row.id());
        var latest = facts.latestNonConflictEventForShare(row.id());
        if (latest != null) {
            fields.put("processedBy", latest.actorUsername());
            fields.put("processedAt", RepairViews.timeValue(latest.occurredAt()));
        }
        audit(
                actor,
                current,
                row.id(),
                row.version(),
                "FACTORY_CONFLICT_REJECTED",
                null,
                null,
                row.version(),
                Map.of("code", code, "fields", fields),
                current.has(Role.ASSET_ADMIN) ? Role.ASSET_ADMIN : Role.WAREHOUSE_OPERATOR);
        throw new RepairConflict(code, fields);
    }

    private RepairViews.FactoryReply reply(Header row, Long scope, Long round) {
        return reply(row, scope, round, null, null, null, null, null, null);
    }

    private RepairViews.FactoryReply reply(
            Header row,
            Long scope,
            Long round,
            String partsChangeId,
            String replacementId,
            String sourceId,
            String replacementAssetId,
            String inboundReceiptId,
            String objectId) {
        Long lockVersion = lockVersion(row);
        var scopeSegment = scope == null ? null
                : RepairViews.factoryScope(json, scopes.find(row.id(), scope));
        var roundSegment = round == null ? null : roundView(round(row.id(), round));
        return RepairViews.factoryReply(
                row,
                lockVersion,
                scopeSegment,
                roundSegment,
                partsChangeId,
                replacementId,
                sourceId,
                replacementAssetId,
                inboundReceiptId,
                objectId);
    }

    /** The frozen reply() lock chip: raw BIGINT lock_version of the single open repair lock. */
    private Long lockVersion(Header row) {
        return headers.findLockVersion(row.assetId(), row.id());
    }

    private RepairViews.FactoryRoundView roundView(RepairFactoryRoundRepository.Round row) {
        var quotes = facts.quotes(row.id()).stream().map(quote -> RepairViews.factoryQuote(json, quote)).toList();
        var cost = facts.cost(row.id());
        return RepairViews.factoryRound(json, row, quotes, cost == null ? null : RepairViews.factoryCostFact(json, cost));
    }

    /**
     * Frozen wire projection of the attachment list rows surfaced under the files key:
     * no key ends in _json and sizeBytes is a BIGINT, so only createdAt is rewritten
     * (Timestamp/LocalDateTime/Instant become ISO instant strings via fileTime(), anything
     * else passes through).
     */
    public record EvidenceFile(
            String objectId,
            String filename,
            String contentType,
            long sizeBytes,
            String scanStatus,
            long businessVersion,
            Object createdAt) {
    }

    public static List<EvidenceFile> fileProjection(List<AttachmentEvidencePort.Metadata> rows) {
        return rows.stream()
                .map(
                        row ->
                                new EvidenceFile(
                                        row.objectId(),
                                        row.filename(),
                                        row.contentType(),
                                        row.sizeBytes(),
                                        row.scanStatus(),
                                        row.businessVersion(),
                                        fileTime(row.createdAt())))
                .toList();
    }

    private static Object fileTime(Object value) {
        if (value instanceof java.sql.Timestamp time) {
            return time.toInstant().toString();
        }
        if (value instanceof java.time.LocalDateTime time) {
            return time.toInstant(java.time.ZoneOffset.UTC).toString();
        }
        if (value instanceof Instant time) {
            return time.toString();
        }
        return value;
    }

    private void closeTodo(long id, String type) {
        db.update(
                "UPDATE fams_todo SET todo_status='CLOSED',closed_at=? WHERE business_type='REPAIR'"
                        + " AND business_id=? AND todo_type=? AND closed_at IS NULL",
                now(),
                id,
                type);
    }

    private long count(String table, long id) {
        if (!List.of("fams_repair_factory_round", "fams_repair_factory_event").contains(table)) {
            throw new IllegalArgumentException("Unsupported factory count");
        }
        return Objects.requireNonNull(
                db.queryForObject(
                        "SELECT COUNT(*) FROM " + table + " WHERE repair_id=?", Long.class, id));
    }

    private long lastId() {
        return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
    }

    private String hash(String operation, long version, Object body) {
        return RepairFactoryPayloads.fingerprint(json, operation, version, body);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
