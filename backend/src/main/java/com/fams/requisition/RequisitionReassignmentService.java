package com.fams.requisition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Transfers ownership only; approval, acceptance facts, deadlines and asset locks remain intact. */
@Profile("fams-product")
@Service
class RequisitionReassignmentService {
    private static final Logger LOG = LoggerFactory.getLogger(RequisitionReassignmentService.class);

    private final JdbcTemplate db;
    private final RequisitionReassignmentRepository repository;
    private final RequisitionActorContext actors;
    private final RequisitionService requisitions;
    private final ObjectMapper json;
    private final Clock clock;

    RequisitionReassignmentService(JdbcTemplate db, RequisitionReassignmentRepository repository,
            RequisitionActorContext actors,
            RequisitionService requisitions, ObjectMapper json, Clock authClock) {
        this.db = db;
        this.repository = repository;
        this.actors = actors;
        this.requisitions = requisitions;
        this.json = json;
        this.clock = authClock;
    }

    @Transactional
    public RequisitionViews.ReassignmentSnapshot inspect(Actor actor, long id) {
        LOG.debug("Inspecting requisition reassignment candidate actor={} requestId={}", actor.id(), id);
        admin(actor);
        var row = processing(id);
        var owner = owner(id);
        var operators = repository.operators(owner.processorAccountId());
        // Evaluation order frozen: checks() takes the demand/allocation/asset locks before the
        // unavailability audit read, exactly as the pre-JAVA-14c Map.of argument order did.
        var items = checks(id);
        var declared = unavailabilityReason(id, owner.ownershipVersion(),
                owner.processorAccountId());
        return new RequisitionViews.ReassignmentSnapshot(
                Long.toString(id),
                row.version(),
                owner.ownershipVersion(),
                Long.toString(owner.processorAccountId()),
                items,
                operators,
                declared);
    }

    @Transactional(rollbackFor = Exception.class)
    public RequisitionViews.Detail declareUnavailable(Actor actor, long id, long version, String key,
            RequisitionUnavailabilityController.Input input) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.WAREHOUSE_OPERATOR)) { throw RequisitionFailure.forbidden(); }
        var row = processing(id);
        var owner = owner(id);
        if (owner.processorAccountId() != current.id()) { throw RequisitionFailure.forbidden(); }
        if (owner.ownershipVersion() != input.ownershipVersion()) {
            throw RequisitionFailure.conflict("REQUISITION_OWNERSHIP_CHANGED");
        }
        String reason = input.reason().strip();
        String digest = digest(id, version, List.of(input.ownershipVersion(), reason));
        var prior = repository.lockDeclarationReply(current.id(), key);
        if (prior != null) {
            if (!digest.equals(prior.payloadSha256())) {
                throw RequisitionFailure.conflict("REQUISITION_IDEMPOTENCY_CONFLICT");
            }
            return json.readValue(prior.responseBodyJson(), RequisitionViews.Detail.class);
        }
        if (row.version() != version) {
            throw RequisitionFailure.conflict("REQUISITION_VERSION_CONFLICT");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        var declared = unavailabilityReason(id, input.ownershipVersion(), current.id());
        if (declared == null) {
            db.update("""
                    INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,
                        resource_id,before_version,after_version,occurred_at,detail_json)
                    VALUES (?,?,'WAREHOUSE_OPERATOR','REQUISITION_PROCESSOR_UNAVAILABLE','REQUISITION',?,?,?,?,?)
                    """, actor.requestId().toString(), current.id(), id, version, version, now,
                    json.writeValueAsString(Map.of("reason", reason, "ownershipVersion", input.ownershipVersion())));
        } else if (!reason.equals(declared)) {
            throw RequisitionFailure.conflict("REQUISITION_UNAVAILABILITY_ALREADY_RECORDED");
        }
        db.update("""
                INSERT INTO fams_todo (pool_type,business_type,business_id,todo_type,todo_status,opened_at)
                VALUES ('ASSET_ADMIN','REQUISITION',?,'REASSIGNMENT_REQUIRED','OPEN',?)
                ON DUPLICATE KEY UPDATE id=fams_todo.id
                """, id, now);
        var result = requisitions.getDetail(actor, id);
        db.update("""
                INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,payload_sha256,
                    result_status,http_status,response_body_json,resource_type,resource_id,resource_version,
                    created_at,completed_at,expires_at)
                VALUES (?,'declareRequisitionProcessorUnavailable',?,?,'SUCCEEDED',200,?,'REQUISITION',?,?,?,?,?)
                """, current.id(), key, digest, json.writeValueAsString(result), id, version,
                now, now, now.plus(24, ChronoUnit.HOURS));
        LOG.info("Declared requisition processor unavailable actor={} requestId={} version={}",
                current.id(), id, version);
        return result;
    }

    private String unavailabilityReason(long id, long ownershipVersion, long processor) {
        return db.queryForList("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(detail_json,'$.reason'))
                FROM fams_audit_event WHERE resource_type='REQUISITION' AND resource_id=?
                    AND action='REQUISITION_PROCESSOR_UNAVAILABLE' AND actor_account_id=?
                    AND JSON_EXTRACT(detail_json,'$.ownershipVersion')=?
                """, String.class, id, processor, ownershipVersion).stream().findFirst().orElse(null);
    }

    @Transactional(rollbackFor = Exception.class)
    public RequisitionViews.Detail reassign(Actor actor, long id, long version, String key,
            RequisitionReassignmentController.Reassignment input) {
        admin(actor);
        String digest = digest(id, version, input);
        var prior = repository.lockReassignmentReply(actor.id(), key);
        if (prior != null) {
            if (!digest.equals(prior.payloadSha256())) {
                throw RequisitionFailure.conflict("REQUISITION_IDEMPOTENCY_CONFLICT");
            }
            return json.readValue(prior.responseBodyJson(), RequisitionViews.Detail.class);
        }
        // Account locks precede receipt/ownership/item/asset locks, matching execution.
        var target = repository.lockTargetAccount(input.processorAccountId());
        if (target == null || !"ENABLED".equals(target.status()) || Boolean.TRUE.equals(target.initialPasswordRequired())
                || !repository.lockEligibleOperator(input.processorAccountId(), target.employeeId())) {
            throw RequisitionFailure.conflict("REQUISITION_PROCESSOR_INVALID");
        }
        var row = processing(id);
        var owner = owner(id);
        if (row.version() != version) { throw RequisitionFailure.conflict("REQUISITION_VERSION_CONFLICT"); }
        if (owner.ownershipVersion() != input.ownershipVersion()
                || owner.processorAccountId() == input.processorAccountId()) {
            throw RequisitionFailure.conflict("REQUISITION_OWNERSHIP_CHANGED"); }
        if (!Boolean.TRUE.equals(input.unsynchronizedResultsChecked())) {
            throw RequisitionFailure.invalid("REQUISITION_REASSIGNMENT_CHECK_REQUIRED"); }
        var checks = checks(id);
        if (checks.size() != input.items().size()
                || input.items().stream().map(RequisitionReassignmentController.Item::id).distinct().count()
                    != checks.size()) { throw RequisitionFailure.conflict(
                            "REQUISITION_REASSIGNMENT_SNAPSHOT_CHANGED"); }
        for (var item : checks) {
            var submitted = input.items().stream().filter(i -> Long.toString(i.id()).equals(item.id()))
                    .findFirst().orElseThrow(() -> RequisitionFailure.conflict(
                            "REQUISITION_REASSIGNMENT_SNAPSHOT_CHANGED"));
            if (submitted.version() != item.version() || !submitted.status().equals(item.status())
                    || submitted.assetVersion() != item.assetVersion()
                    || submitted.lockVersion() != item.lockVersion()) {
                throw RequisitionFailure.conflict("REQUISITION_REASSIGNMENT_SNAPSHOT_CHANGED"); }
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        db.update("UPDATE fams_requisition_ownership SET processor_account_id=?,"
                + "ownership_version=ownership_version+1 WHERE id=?",
                input.processorAccountId(), owner.id());
        db.update("UPDATE fams_requisition SET version=version+1,updated_at=? WHERE id=?",
                now, id);
        db.update("UPDATE fams_todo SET assignee_account_id=? WHERE business_type='REQUISITION' "
                + "AND business_id=? AND pool_type='WAREHOUSE_OPERATOR' AND closed_at IS NULL",
                input.processorAccountId(), id);
        db.update("""
                UPDATE fams_todo SET todo_status='CLOSED',closed_at=?
                WHERE business_type='REQUISITION' AND business_id=?
                    AND todo_type='REASSIGNMENT_REQUIRED' AND active_guard=1
                """, now, id);
        var details = Map.of("previousProcessorAccountId", Long.toString(owner.processorAccountId()),
                "processorAccountId", Long.toString(input.processorAccountId()),
                "ownershipVersionBefore", input.ownershipVersion(),
                "ownershipVersionAfter", input.ownershipVersion() + 1, "reason", input.reason(),
                "evidence", input.evidence(), "unsynchronizedResultsChecked", true,
                "items", checks.stream().map(RequisitionReassignmentService::auditItem).toList());
        db.update("INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,"
                + "resource_type,resource_id,before_version,after_version,occurred_at,detail_json) "
                + "VALUES (?,?,'ASSET_ADMIN','REQUISITION_CONTROLLED_REASSIGNMENT','REQUISITION',?,?,?,?,?)",
                actor.requestId().toString(), actor.id(), id, version, version + 1, now,
                json.writeValueAsString(details));
        var result = requisitions.getDetail(actor, id);
        db.update("INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,"
                + "payload_sha256,result_status,http_status,response_body_json,resource_type,resource_id,"
                + "resource_version,created_at,completed_at,expires_at) "
                + "VALUES (?,'reassignRequisition',?,?,'SUCCEEDED',200,?,'REQUISITION',?,?,?,?,?)",
                actor.id(), key, digest, json.writeValueAsString(result), id, version + 1,
                now, now, now.plus(24, ChronoUnit.HOURS));
        LOG.info("Controlled reassignment of requisition id={} to processor={} actor={}",
                id, input.processorAccountId(), actor.id());
        return result;
    }

    private RequisitionActorContext.Current admin(Actor actor) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) { throw RequisitionFailure.forbidden(); }
        return current;
    }

    private RequisitionReassignmentRepository.Header processing(long id) {
        var row = repository.lockHeader(id);
        if (row == null) { throw RequisitionFailure.unavailable(); }
        if (!List.of("WAREHOUSE_PROCESSING", "WAITING_HANDOVER").contains(row.requestStatus())) {
            throw RequisitionFailure.conflict("REQUISITION_NOT_PROCESSING");
        }
        return row;
    }

    private RequisitionReassignmentRepository.Owner owner(long id) {
        var rows = repository.lockOwners(id);
        if (rows.size() != 1) { throw RequisitionFailure.conflict("REQUISITION_OWNERSHIP_CHANGED"); }
        return rows.getFirst();
    }

    private List<RequisitionViews.ReassignmentItem> checks(long id) {
        // Lock demands too: an unallocated quantity is still part of the approved whole order.
        repository.lockDemands(id);
        var rows = repository.lockAllocations(id);
        List<RequisitionViews.ReassignmentItem> result = new ArrayList<>();
        for (var row : rows) {
            var asset = repository.lockAsset(row.assetId());
            var locks = repository.lockActiveAssetLinks(id, row);
            boolean pending = !List.of("RECEIVED", "CANCELLED").contains(row.allocationStatus());
            if ((pending && locks.size() != 1) || (!pending && !locks.isEmpty())) {
                throw RequisitionFailure.conflict("REQUISITION_ASSET_LOCK_CONFLICT");
            }
            result.add(new RequisitionViews.ReassignmentItem(Long.toString(row.id()), row.version(),
                    row.allocationStatus(), asset.version(), pending ? locks.getFirst() : -1L, asset.assetCode()));
        }
        return result;
    }

    static Map<String, Object> auditItem(RequisitionViews.ReassignmentItem item) {
        return Map.of("id", item.id(), "version", item.version(), "status", item.status(),
                "assetVersion", item.assetVersion(), "lockVersion", item.lockVersion(), "assetCode", item.assetCode());
    }

    private String digest(long id, long version, Object input) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (id + ":" + version + ":" + json.writeValueAsString(input)).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
