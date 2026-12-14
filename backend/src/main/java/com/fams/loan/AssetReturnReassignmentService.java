package com.fams.loan;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.transaction.annotation.Isolation;
import tools.jackson.databind.ObjectMapper;

/** Transfers ownership only; approval, acceptance facts, deadlines and asset locks remain intact. */
@Profile("fams-product")
@Service
class AssetReturnReassignmentService {
    private static final Logger LOG = LoggerFactory.getLogger(AssetReturnReassignmentService.class);

    private final JdbcTemplate db;
    private final AssetReturnRepository repository;
    private final RequisitionActorContext actors;
    private final AssetReturnService returns;
    private final ObjectMapper json;
    private final Clock clock;

    AssetReturnReassignmentService(JdbcTemplate db, AssetReturnRepository repository, RequisitionActorContext actors,
            AssetReturnService returns, ObjectMapper json, Clock authClock) {
        this.db = db;
        this.repository = repository;
        this.actors = actors;
        this.returns = returns;
        this.json = json;
        this.clock = authClock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public LoanViews.ReassignmentSnapshot inspect(Actor actor, long id) {
        LOG.debug("Inspecting asset return reassignment candidate actor={} returnId={}", actor.id(), id);
        admin(actor);
        var row = processing(id);
        var operators = repository.reassignmentProcessors(row.processorAccountId());
        var items = checks(row);
        var declared = unavailabilityReason(id, row.ownershipVersion(), row.processorAccountId());
        return new LoanViews.ReassignmentSnapshot(Long.toString(id), row.version(), row.ownershipVersion(),
                row.processorAccountId().toString(), items, operators, declared);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturnDetail declareUnavailable(Actor actor, long id, long version, String key,
            AssetReturnUnavailabilityController.Input input) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.WAREHOUSE_OPERATOR)) { throw new LoanFailure("RETURN_FORBIDDEN", 403); }
        var row = processing(id);
        if (row.processorAccountId() != current.id()) { throw new LoanFailure("RETURN_FORBIDDEN", 403); }
        if (row.ownershipVersion() != input.ownershipVersion()) {
            throw conflict("RETURN_OWNERSHIP_CHANGED");
        }
        String reason = input.reason().strip();
        String digest = digest(id, version, List.of(input.ownershipVersion(), reason));
        var receipt = repository.lockReassignmentReceipt(current.id(), "declareAssetReturnProcessorUnavailable", key, false);
        if (receipt != null) {
            if (!digest.equals(receipt.payloadSha256())) {
                throw conflict("RETURN_IDEMPOTENCY_CONFLICT");
            }
            return json.readValue(receipt.responseBodyJson(), LoanViews.AssetReturnDetail.class);
        }
        if (row.version() != version) {
            throw conflict("RETURN_VERSION_CONFLICT");
        }
        if (repository.lockReassignmentVersions(id, row.assetId()).size() != 1) {
            throw conflict("RETURN_ASSET_LOCK_CONFLICT");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        var declared = unavailabilityReason(id, input.ownershipVersion(), current.id());
        if (declared == null) {
            db.update("""
                    INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,
                        resource_id,before_version,after_version,occurred_at,detail_json)
                    VALUES (?,?,'WAREHOUSE_OPERATOR','RETURN_PROCESSOR_UNAVAILABLE','ASSET_RETURN',?,?,?,?,?)
                    """, actor.requestId().toString(), current.id(), id, version, version, now,
                    json.writeValueAsString(Map.of("reason", reason, "ownershipVersion", input.ownershipVersion())));
        } else if (!reason.equals(declared)) {
            throw conflict("RETURN_UNAVAILABILITY_ALREADY_RECORDED");
        }
        db.update("""
                INSERT INTO fams_todo (pool_type,business_type,business_id,todo_type,todo_status,opened_at)
                VALUES ('ASSET_ADMIN','ASSET_RETURN',?,'REASSIGNMENT_REQUIRED','OPEN',?)
                ON DUPLICATE KEY UPDATE id=fams_todo.id
                """, id, now);
        var result = returns.get(actor, id);
        db.update("""
                INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,payload_sha256,
                    result_status,http_status,response_body_json,resource_type,resource_id,resource_version,
                    created_at,completed_at,expires_at)
                VALUES (?,'declareAssetReturnProcessorUnavailable',?,?,'SUCCEEDED',200,?,'ASSET_RETURN',?,?,?,?,?)
                """, current.id(), key, digest, json.writeValueAsString(result), id, version,
                now, now, now.plus(24, ChronoUnit.HOURS));
        LOG.info("Declared asset return processor unavailable actor={} returnId={} version={}",
                current.id(), id, version);
        return result;
    }

    private String unavailabilityReason(long id, long ownershipVersion, long processor) {
        return db.queryForList("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(detail_json,'$.reason'))
                FROM fams_audit_event WHERE resource_type='ASSET_RETURN' AND resource_id=?
                    AND action='RETURN_PROCESSOR_UNAVAILABLE' AND actor_account_id=?
                    AND JSON_EXTRACT(detail_json,'$.ownershipVersion')=?
                """, String.class, id, processor, ownershipVersion).stream().findFirst().orElse(null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public LoanViews.AssetReturnDetail reassign(Actor actor, long id, long version, String key,
            AssetReturnReassignmentController.Reassignment input) {
        admin(actor);
        String digest = digest(id, version, input);
        var receipt = repository.lockReassignmentReceipt(actor.id(), "reassignAssetReturn", key, true);
        if (receipt != null) {
            if (!digest.equals(receipt.payloadSha256())) {
                throw conflict("RETURN_IDEMPOTENCY_CONFLICT");
            }
            return json.readValue(receipt.responseBodyJson(), LoanViews.AssetReturnDetail.class);
        }
        // Lock and validate the new processor before reading return ownership and asset state.
        var target = repository.lockProcessor(input.processorAccountId());
        if (target == null || !"ENABLED".equals(target.status()) || Boolean.TRUE.equals(target.initialPasswordRequired())
                || !repository.lockEligibleProcessor(input.processorAccountId(), target.employeeId())) {
            throw conflict("RETURN_PROCESSOR_INVALID");
        }
        var row = processing(id);
        if (row.version() != version) { throw conflict("RETURN_VERSION_CONFLICT"); }
        if (row.ownershipVersion() != input.ownershipVersion()
                || row.processorAccountId() == input.processorAccountId()) {
            throw conflict("RETURN_OWNERSHIP_CHANGED"); }
        if (!Boolean.TRUE.equals(input.unsynchronizedResultsChecked())) {
            throw invalid("RETURN_REASSIGNMENT_CHECK_REQUIRED"); }
        var checks = checks(row);
        if (checks.size() != input.items().size()
                || input.items().stream().map(AssetReturnReassignmentController.Item::id).distinct().count()
                    != checks.size()) { throw conflict("RETURN_REASSIGNMENT_SNAPSHOT_CHANGED"); }
        for (var item : checks) {
            var submitted = input.items().stream().filter(i -> Long.toString(i.id()).equals(item.id()))
                    .findFirst().orElseThrow(() -> conflict("RETURN_REASSIGNMENT_SNAPSHOT_CHANGED"));
            if (submitted.version() != item.version() || !submitted.status().equals(item.status())
                    || submitted.assetVersion() != item.assetVersion()
                    || submitted.lockVersion() != item.lockVersion()) {
                throw conflict("RETURN_REASSIGNMENT_SNAPSHOT_CHANGED"); }
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        db.update("UPDATE fams_asset_return SET processor_account_id=?,ownership_version=ownership_version+1,"
                + "version=version+1 WHERE id=?", input.processorAccountId(), id);
        db.update("UPDATE fams_todo SET assignee_account_id=? WHERE business_type='ASSET_RETURN' "
                + "AND business_id=? AND pool_type='WAREHOUSE_OPERATOR' AND closed_at IS NULL",
                input.processorAccountId(), id);
        db.update("""
                UPDATE fams_todo SET todo_status='CLOSED',closed_at=?
                WHERE business_type='ASSET_RETURN' AND business_id=?
                    AND todo_type='REASSIGNMENT_REQUIRED' AND active_guard=1
                """, now, id);
        var details = Map.of("previousProcessorAccountId", row.processorAccountId().toString(),
                "processorAccountId", Long.toString(input.processorAccountId()),
                "ownershipVersionBefore", input.ownershipVersion(),
                "ownershipVersionAfter", input.ownershipVersion() + 1, "reason", input.reason(),
                "evidence", input.evidence(), "unsynchronizedResultsChecked", true, "items", checks);
        db.update("INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,"
                + "resource_type,resource_id,before_version,after_version,occurred_at,detail_json) "
                + "VALUES (?,?,'ASSET_ADMIN','RETURN_CONTROLLED_REASSIGNMENT','ASSET_RETURN',?,?,?,?,?)",
                actor.requestId().toString(), actor.id(), id, version, version + 1, now,
                json.writeValueAsString(details));
        var result = returns.get(actor, id);
        db.update("INSERT INTO fams_idempotency_record (actor_account_id,operation_id,idempotency_key,"
                + "payload_sha256,result_status,http_status,response_body_json,resource_type,resource_id,"
                + "resource_version,created_at,completed_at,expires_at) "
                + "VALUES (?,'reassignAssetReturn',?,?,'SUCCEEDED',200,?,'ASSET_RETURN',?,?,?,?,?)",
                actor.id(), key, digest, json.writeValueAsString(result), id, version + 1,
                now, now, now.plus(24, ChronoUnit.HOURS));
        LOG.info("Controlled reassignment of asset return id={} to processor={} actor={}",
                id, input.processorAccountId(), actor.id());
        return result;
    }

    private RequisitionActorContext.Current admin(Actor actor) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) { throw new LoanFailure("RETURN_FORBIDDEN", 403); }
        return current;
    }

    private AssetReturnRepository.ReturnRow processing(long id) {
        var row = repository.lockReturn(id);
        if (!"WAREHOUSE_PROCESSING".equals(row.returnStatus()) || row.processorAccountId() == null) {
            throw conflict("RETURN_NOT_PROCESSING");
        }
        return row;
    }

    private List<LoanViews.ReassignmentItem> checks(AssetReturnRepository.ReturnRow row) {
        var asset = repository.lockAsset(row.assetId());
        if (asset.version() != row.assetVersion()
                || !List.of("BORROWED", "IN_USE").contains(asset.lifecycleStatus())
                || !"NORMAL".equals(asset.exceptionStatus())) {
            throw conflict("RETURN_ASSET_CHANGED");
        }
        var locks = repository.lockReassignmentVersions(row.id(), row.assetId());
        if (locks.size() != 1) { throw conflict("RETURN_ASSET_LOCK_CONFLICT"); }
        return List.of(new LoanViews.ReassignmentItem(Long.toString(row.id()), row.version(), row.returnStatus(),
                asset.version(), locks.getFirst(), asset.assetCode()));
    }

    private LoanFailure conflict(String code) { return new LoanFailure(code, 409); }
    private LoanFailure invalid(String code) { return new LoanFailure(code, 400); }

    private String digest(long id, long version, Object input) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (id + ":" + version + ":" + json.writeValueAsString(input)).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
