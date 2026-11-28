package com.fams.inbound;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fams.auth.InboundActorContext;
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
class InboundReassignmentService {
    private static final Logger LOG = LoggerFactory.getLogger(InboundReassignmentService.class);
    private final JdbcTemplate db;
    private final InboundReassignmentRepository repository;
    private final RequisitionActorContext actors;
    private final InboundService inbound;
    private final ObjectMapper json;
    private final Clock clock;

    InboundReassignmentService(JdbcTemplate db, InboundReassignmentRepository repository, RequisitionActorContext actors,
            InboundService inbound, ObjectMapper json, Clock authClock) {
        this.db = db;
        this.repository = repository;
        this.actors = actors;
        this.inbound = inbound;
        this.json = json;
        this.clock = authClock;
    }

    @Transactional
    public InboundViews.ReassignmentSnapshot inspect(Actor actor, long id) {
        admin(actor);
        var row = processing(id);
        var owner = owner(id);
        var operators = repository.operators(owner.processorAccountId());
        var items = checks(id);
        LOG.debug("Inbound reassignment snapshot requested id {}.", id);
        return new InboundViews.ReassignmentSnapshot(
                Long.toString(id),
                row.version(),
                owner.ownershipVersion(),
                Long.toString(owner.processorAccountId()),
                items,
                operators,
                unavailabilityDeclared(owner) ? owner.unavailableReason() : null);
    }

    @Transactional(rollbackFor = Exception.class)
    public InboundViews.Receipt reassign(Actor actor, long id, long version, String key,
            InboundReassignmentController.Reassignment input) {
        var current = admin(actor);
        String digest = digest(id, version, input);
        var prior = repository.lockReply(actor.id(), "reassignInboundReceipt", key);
        if (prior != null) {
            if (!digest.equals(prior.payloadSha256())) {
                throw InboundFailure.conflict("INBOUND_IDEMPOTENCY_CONFLICT");
            }
            return json.readValue(prior.responseJson(), InboundViews.Receipt.class);
        }
        // The account locks precede the receipt, ownership, item and asset locks.
        var target = repository.lockTargetAccount(input.processorAccountId());
        if (target == null || !"ENABLED".equals(target.status()) || target.initialPasswordRequired()
                || !repository.lockEligibleOperator(input.processorAccountId(), target.employeeId())) {
            throw InboundFailure.conflict("INBOUND_PROCESSOR_INVALID");
        }
        var row = processing(id);
        var owner = owner(id);
        if (row.version() != version) { throw InboundFailure.conflict("INBOUND_VERSION_CONFLICT"); }
        if (owner.ownershipVersion() != input.ownershipVersion()
                || owner.processorAccountId() == input.processorAccountId()) {
            throw InboundFailure.conflict("INBOUND_OWNERSHIP_CHANGED"); }
        if (!Boolean.TRUE.equals(input.unsynchronizedResultsChecked())) {
            throw InboundFailure.invalid("INBOUND_REASSIGNMENT_CHECK_REQUIRED"); }
        var checks = checks(id);
        if (checks.size() != input.items().size()
                || input.items().stream().map(InboundReassignmentController.Item::id).distinct().count()
                    != checks.size()) { throw InboundFailure.conflict("INBOUND_REASSIGNMENT_SNAPSHOT_CHANGED"); }
        for (var item : checks) {
            var submitted = input.items().stream().filter(i -> Long.toString(i.id()).equals(item.id()))
                    .findFirst().orElseThrow(() -> InboundFailure.conflict("INBOUND_REASSIGNMENT_SNAPSHOT_CHANGED"));
            if (submitted.version() != item.version() || !submitted.status().equals(item.status())
                    || submitted.assetVersion() != item.assetVersion()
                    || submitted.lockVersion() != item.lockVersion()) {
                throw InboundFailure.conflict("INBOUND_REASSIGNMENT_SNAPSHOT_CHANGED"); }
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        db.update("UPDATE fams_inbound_processing_ownership SET processor_account_id=?,"
                + "processor_username_snapshot=?,ownership_version=ownership_version+1,"
                + "unavailable_at=NULL,unavailable_reason=NULL,unavailable_ownership_version=NULL WHERE id=?",
                input.processorAccountId(), repository.username(input.processorAccountId()), owner.id());
        db.update("UPDATE fams_inbound_receipt SET version=version+1,updated_at=?,updated_by=? WHERE id=?",
                now, actor.id(), id);
        db.update("UPDATE fams_todo SET assignee_account_id=? WHERE business_type='INBOUND' "
                + "AND business_id=? AND pool_type='WAREHOUSE_OPERATOR' AND closed_at IS NULL",
                input.processorAccountId(), id);
        var details = Map.of("previousProcessorAccountId", Long.toString(owner.processorAccountId()),
                "processorAccountId", Long.toString(input.processorAccountId()),
                "ownershipVersionBefore", input.ownershipVersion(),
                "ownershipVersionAfter", input.ownershipVersion() + 1, "reason", input.reason(),
                "evidence", input.evidence(), "unsynchronizedResultsChecked", true, "items",
                checks.stream().map(InboundReassignmentService::auditItem).toList());
        db.update("INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,"
                + "resource_type,resource_id,before_version,after_version,occurred_at,detail_json) "
                + "VALUES (?,?,'ASSET_ADMIN','INBOUND_CONTROLLED_REASSIGNMENT','INBOUND',?,?,?,?,?)",
                actor.requestId().toString(), actor.id(), id, version, version + 1, now,
                json.writeValueAsString(details));
        var result = inbound.getDetail(new InboundActorContext.Actor(actor.id(), current.username(),
                "ASSET_ADMIN", actor.requestId().toString()), id);
        db.update("INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,"
                + "payload_sha256,result_status,http_status,response_body_json,resource_type,resource_id,"
                + "resource_version,created_at,completed_at,expires_at) "
                + "VALUES (?,'reassignInboundReceipt',?,?,'SUCCEEDED',200,?,'INBOUND',?,?,?,?,?)",
                actor.id(), key, digest, json.writeValueAsString(result), id, version + 1,
                now, now, now.plus(24, ChronoUnit.HOURS));
        LOG.info("Inbound receipt {} reassigned by actor {}.", id, actor.id());
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public InboundViews.UnavailabilityResult declareUnavailable(Actor actor, long id, long version, String key,
            InboundReassignmentController.Unavailability input) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.WAREHOUSE_OPERATOR)) {
            throw new InboundFailure("INBOUND_FORBIDDEN", "Warehouse operator required", 403);
        }
        var row = processing(id);
        var owner = owner(id);
        if (owner.processorAccountId() != current.id()) {
            throw new InboundFailure("INBOUND_FORBIDDEN", "Current warehouse operator required", 403);
        }
        String reason = input.reason().strip();
        String digest = digest(id, version, Map.of("ownershipVersion", input.ownershipVersion(), "reason", reason));
        var prior = repository.lockReply(actor.id(), "declareInboundProcessorUnavailable", key);
        if (prior != null) {
            if (!digest.equals(prior.payloadSha256())) {
                throw InboundFailure.conflict("INBOUND_IDEMPOTENCY_CONFLICT");
            }
            return json.readValue(prior.responseJson(), InboundViews.UnavailabilityResult.class);
        }
        if (row.version() != version) {
            throw InboundFailure.conflict("INBOUND_VERSION_CONFLICT");
        }
        if (owner.ownershipVersion() != input.ownershipVersion()) {
            throw InboundFailure.conflict("INBOUND_OWNERSHIP_CHANGED");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        boolean alreadyDeclared = unavailabilityDeclared(owner);
        if (alreadyDeclared && !reason.equals(owner.unavailableReason())) {
            throw InboundFailure.conflict("INBOUND_UNAVAILABILITY_ALREADY_RECORDED");
        }
        if (!alreadyDeclared) {
            db.update("""
                    UPDATE fams_inbound_processing_ownership
                    SET unavailable_at=?,unavailable_reason=?,unavailable_ownership_version=?
                    WHERE id=?
                    """, now, reason, input.ownershipVersion(), owner.id());
            db.update("""
                    INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,
                        resource_id,before_version,after_version,occurred_at,detail_json)
                    VALUES (?,?,'WAREHOUSE_OPERATOR','INBOUND_PROCESSOR_UNAVAILABLE','INBOUND',?,?,?,?,?)
                    """, actor.requestId().toString(), actor.id(), id, version, version, now,
                    json.writeValueAsString(Map.of("reason", reason, "ownershipVersion", input.ownershipVersion())));
        }
        db.update("""
                INSERT INTO fams_todo (pool_type,business_type,business_id,todo_type,todo_status,opened_at)
                VALUES ('ASSET_ADMIN','INBOUND',?,'REASSIGNMENT_REQUIRED','OPEN',?)
                ON DUPLICATE KEY UPDATE id=fams_todo.id
                """, id, now);
        var result = new InboundViews.UnavailabilityResult(Long.toString(id), true);
        db.update("""
                INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,payload_sha256,
                    result_status,http_status,response_body_json,resource_type,resource_id,
                    resource_version,created_at,completed_at,expires_at)
                VALUES (?,'declareInboundProcessorUnavailable',?,?,'SUCCEEDED',200,?,'INBOUND',?,?,?,?,?)
                """, actor.id(), key, digest, json.writeValueAsString(result), id, version,
                now, now, now.plus(24, ChronoUnit.HOURS));
        LOG.info("Inbound receipt {} processing marked unavailable by actor {}.", id, actor.id());
        return result;
    }

    private boolean unavailabilityDeclared(InboundReassignmentRepository.Owner owner) {
        Long declared = owner.unavailableOwnershipVersion();
        return declared != null && declared == owner.ownershipVersion();
    }

    private RequisitionActorContext.Current admin(Actor actor) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) { throw new InboundFailure("INBOUND_FORBIDDEN",
                "Asset administrator required", 403); }
        return current;
    }

    private InboundReassignmentRepository.Receipt processing(long id) {
        var row = repository.lockReceipt(id);
        if (row == null) {
            throw InboundFailure.missing();
        }
        if (!"WAREHOUSE_PROCESSING".equals(row.status())) {
            throw InboundFailure.conflict("INBOUND_NOT_PROCESSING");
        }
        return row;
    }

    private InboundReassignmentRepository.Owner owner(long id) {
        var rows = repository.lockOwners(id);
        if (rows.size() != 1) {
            throw InboundFailure.conflict("INBOUND_OWNERSHIP_CHANGED");
        }
        return rows.getFirst();
    }

    private List<InboundViews.ReassignmentItem> checks(long id) {
        var rows = repository.lockItems(id);
        var result = new ArrayList<InboundViews.ReassignmentItem>();
        for (var row : rows) {
            long assetVersion = repository.lockAssetVersion(row.assetId());
            var locks = repository.lockActiveAssetLinks(id, row);
            boolean pending = "PENDING".equals(row.status());
            if ((pending && locks.size() != 1) || (!pending && !locks.isEmpty())) {
                throw InboundFailure.conflict("INBOUND_ASSET_LOCK_CONFLICT");
            }
            result.add(new InboundViews.ReassignmentItem(Long.toString(row.id()), row.version(), row.status(),
                    assetVersion, pending ? locks.getFirst() : -1L, row.assetCode(),
                    Long.toString(row.warehouseId()), Long.toString(row.locationId())));
        }
        return result;
    }

    private static Map<String, Object> auditItem(InboundViews.ReassignmentItem item) {
        return Map.of("id", item.id(), "version", item.version(), "status", item.status(),
                "assetVersion", item.assetVersion(), "lockVersion", item.lockVersion(),
                "assetCode", item.assetCode(), "warehouseId", item.warehouseId(), "locationId", item.locationId());
    }

    private String digest(long id, long version, Object input) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (id + ":" + version + ":" + json.writeValueAsString(input)).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
