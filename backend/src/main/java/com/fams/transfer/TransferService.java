package com.fams.transfer;

import com.fams.asset.AssetHandoverPort;
import com.fams.asset.AssetTransferPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.proxy.ProxyViews;
import com.fams.transfer.TransferReadRepository.GrantLookup;
import com.fams.transfer.TransferReadRepository.Item;
import com.fams.transfer.TransferReadRepository.Summary;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** All facts, custody changes, locks, audit and replay records share one short transaction. */
@Service
@Profile("fams-product")
class TransferService {
    private static final Logger LOG = LoggerFactory.getLogger(TransferService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate db;
    private final TransferReadRepository reads;
    private final ObjectMapper json;
    private final Clock clock;
    private final RequisitionActorContext actors;
    private final AssetTransferPort assets;
    private final AssetHandoverPort handover;

    TransferService(
            JdbcTemplate db,
            TransferReadRepository reads,
            ObjectMapper json,
            Clock clock,
            RequisitionActorContext actors,
            AssetTransferPort assets,
            AssetHandoverPort handover) {
        this.db = db;
        this.reads = reads;
        this.json = json;
        this.clock = clock;
        this.actors = actors;
        this.assets = assets;
        this.handover = handover;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransferViews.Page<TransferViews.EligibleAsset> eligible(Actor actor, Long assetId, int page, int size) {
        var current = actors.revalidateLocked(actor);
        var rows = reads.eligible(current, assetId, page, size);
        LOG.debug("Transfer eligible assets requested page {} size {}.", page, size);
        return new TransferViews.Page<>(
                rows.items().stream().map(TransferViews::eligibleAsset).toList(), rows.total(), page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransferViews.CatalogPage catalog(Actor actor, String kind, Long organization, int page, int size) {
        var current = actors.revalidateLocked(actor);
        if ("personnel".equals(kind)) {
            role(current, Role.ASSET_ADMIN);
        }
        Long filter = "employee".equals(kind) ? Long.valueOf(requireOrganization(organization)) : null;
        LOG.debug("Transfer catalog kind {} page {} size {} requested.", kind, page, size);
        return new TransferViews.CatalogPage(
                reads.catalog(kind, filter, page, size).stream()
                        .map(row -> TransferViews.catalogChoice(kind, row)).toList(),
                page, size);
    }

    private long requireOrganization(Long id) {
        if (id == null || id < 1) {
            throw new TransferFailure("TRANSFER_ORGANIZATION_REQUIRED", 400);
        }
        return id;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransferViews.PersonnelHandover personnel(Actor actor, long employee) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.ASSET_ADMIN);
        var person = reads.employee(employee);
        var assets = reads.handoverAssets(employee);
        var receipts = reads.receiptRefs(employee);
        var processing = reads.processing(employee);
        var loans = reads.openLoans(employee);
        var returns = reads.openReturns(employee);
        var requisitions = reads.openRequisitions(employee);
        LOG.debug("Personnel handover snapshot requested employee {}.", employee);
        return new TransferViews.PersonnelHandover(
                TransferViews.employeeRef(person),
                assets.stream().map(TransferViews::handoverAsset).toList(),
                receipts.stream().map(TransferViews::pendingReceiptRef).toList(),
                processing.stream().map(TransferViews::processingTransferRef).toList(),
                loans.stream().map(TransferViews::openLoanRef).toList(),
                returns.stream().map(TransferViews::openReturnRef).toList(),
                requisitions.stream().map(TransferViews::openRequisitionRef).toList(),
                reads.openInventoryTaskIds(employee),
                reads.openRepairIds(employee));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransferViews.Page<TransferViews.Summary> list(Actor actor, int page, int size) {
        var current = actors.revalidateLocked(actor);
        var rows = reads.requests(current, page, size);
        LOG.debug("Transfer requests listed by actor {} page {} size {}.", actor.id(), page, size);
        return new TransferViews.Page<>(
                rows.items().stream().map(TransferViews::summary).toList(), rows.total(), page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransferViews.Detail get(Actor actor, long id) {
        var current = actors.revalidateLocked(actor);
        var request = request(id);
        visible(current, request);
        LOG.debug("Transfer request detail requested id {}.", id);
        return detail(request);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public TransferViews.Detail create(Actor actor, String key, TransferController.Draft input) {
        var current = actors.revalidateLocked(actor);
        String hash = digest("create", input);
        var replay = replay(current, "create", key, hash, TransferViews.Detail.class);
        if (replay != null) {
            return replay;
        }
        long id = createDraft(actor, current, input, null);
        LOG.info("Transfer request {} created by actor {}.", id, actor.id());
        return finish(current, "create", key, hash, detail(request(id)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public TransferViews.Detail createFromLoss(Actor actor, long asset, long version,
            AssetTransferPort.Target target, String reason, LossTransferPort.Source loss) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.WAREHOUSE_OPERATOR);
        long id = createDraft(actor, current, new TransferController.Draft(
                reason, List.of(new TransferController.Item(asset, version, target))), loss);
        var item = items(id).getFirst();
        if (db.update("UPDATE fams_asset_business_lock SET business_type='TRANSFER',"
                + "business_id=?,business_item_id=?,lock_version=lock_version+1"
                + " WHERE asset_id=? AND business_type='LOST_REPORT' AND business_id=?"
                + " AND business_item_id=? AND lock_version=? AND released_at IS NULL",
                id, item.id(), asset, loss.reportId(), loss.lossItemId(), loss.lockVersion()) != 1) {
            throw new TransferFailure("TRANSFER_LOCK_CHANGED", 409);
        }
        submit(id);
        event(actor, current, id, item.id(), "TRANSFER_FROM_LOSS_RECOVERY",
                Map.of("reportId", Long.toString(loss.reportId()), "lossItemId", Long.toString(loss.lossItemId())));
        LOG.info("Transfer request {} created from loss asset {}.", id, asset);
        return detail(request(id));
    }

    private long createDraft(Actor actor, Current current, TransferController.Draft input,
            LossTransferPort.Source loss) {
        if (input.items().stream().map(TransferController.Item::assetId).distinct().count()
                != input.items().size()) {
            throw new TransferFailure("TRANSFER_DUPLICATE_ASSET", 400);
        }
        db.update(
                "INSERT INTO fams_transfer (creator_account_id,reason,created_at,updated_at) VALUES"
                        + " (?,?,?,?)",
                current.id(),
                input.reason(),
                now(),
                now());
        long id = lastId();
        for (var inputItem :
                input.items().stream()
                        .sorted(Comparator.comparingLong(TransferController.Item::assetId))
                        .toList()) {
            var source = assets.snapshot(inputItem.assetId(), inputItem.assetVersion());
            sourceAllowed(current, source);
            var target = assets.validateTarget(source, inputItem.target());
            boolean receipt = receiptRequired(source, target);
            String parameter = reads.parameterSnapshot(source.parameterVersionId());
            if (loss != null) {
                var snapshot = (tools.jackson.databind.node.ObjectNode) json.readTree(parameter);
                snapshot.set("lossRecovery", json.valueToTree(loss));
                parameter = json.writeValueAsString(snapshot);
            }
            db.update(
                    "INSERT INTO fams_transfer_item"
                        + " (request_id,asset_id,asset_version,source_snapshot_json,"
                        + "target_snapshot_json,parameter_snapshot_json,"
                        + "receiver_employee_id,receipt_required)"
                        + " VALUES (?,?,?,?,?,?,?,?)",
                    id,
                    inputItem.assetId(),
                    inputItem.assetVersion(),
                    json.writeValueAsString(source),
                    json.writeValueAsString(inputItem.target()),
                    parameter,
                    receipt ? inputItem.target().employeeId() : null,
                    receipt);
        }
        event(
                actor,
                current,
                id,
                null,
                "TRANSFER_DRAFT_CREATED",
                Map.of("count", input.items().size()));
        return id;
    }

    @Transactional(
            propagation = Propagation.REQUIRED,
            isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class)
    public TransferViews.Detail action(Actor actor, long id, long version, String key, String action) {
        var current = actors.revalidateLocked(actor);
        var request = request(id);
        visible(current, request);
        String hash = digest(action + ":" + id + ":" + version, Map.of());
        var replay = replay(current, action, key, hash, TransferViews.Detail.class);
        if (replay != null) {
            return replay;
        }
        version(request.version(), version);
        switch (action) {
            case "submit" -> {
                creator(current, request);
                if (List.of("REJECTED", "CANCELLED").contains(request.requestStatus())) {
                    resubmitLoss(id);
                    break;
                }
                state(request, "DRAFT");
                for (var item : items(id)) {
                    var source = source(item);
                    sourceAllowed(current, source);
                    assets.validateTarget(source, target(item));
                    db.update(
                            "INSERT INTO fams_asset_business_lock"
                                + " (asset_id,business_type,business_id,business_item_id,acquired_at)"
                                + " VALUES (?,'TRANSFER',?,?,?)",
                            item.assetId(),
                            id,
                            item.id(),
                            now());
                }
                submit(id);
            }
            case "cancel" -> {
                creator(current, request);
                if (!List.of("DRAFT", "PENDING_APPROVAL").contains(request.requestStatus())) {
                    throw new TransferFailure("TRANSFER_PHYSICAL_RECOVERY_REQUIRED", 409);
                }
                if ("PENDING_APPROVAL".equals(request.requestStatus())) {
                    for (var item : items(id)) {
                        endWithoutFulfillment(item);
                    }
                }
                db.update(
                        "UPDATE fams_transfer_item SET item_status='CANCELLED',version=version+1"
                                + " WHERE request_id=?",
                        id);
                updateState(id, "CANCELLED");
                closeTodos(id);
            }
            case "claim" -> {
                role(current, Role.WAREHOUSE_OPERATOR);
                state(request, "WAITING_WAREHOUSE_CLAIM");
                for (var item : items(id)) {
                    active(item);
                }
                db.update(
                        "UPDATE fams_transfer SET processor_account_id=? WHERE id=?",
                        current.id(),
                        id);
                updateState(id, "PROCESSING");
                closeTodos(id);
                todo(id, "EXECUTION", "WAREHOUSE_OPERATOR", current.id());
            }
            default -> throw new TransferFailure("TRANSFER_ACTION_INVALID", 400);
        }
        event(
                actor,
                current,
                id,
                null,
                "TRANSFER_" + action.toUpperCase(java.util.Locale.ROOT),
                Map.of());
        LOG.info("Transfer request {} action {} executed by actor {}.", id, action, actor.id());
        return finish(current, action, key, hash, detail(request(id)));
    }

    private void submit(long id) {
        updateState(id, "PENDING_APPROVAL");
        todo(id, "APPROVAL", "ASSET_ADMIN", null);
    }

    private void resubmitLoss(long id) {
        var currentItems = items(id);
        if (currentItems.size() != 1 || !lossSourced(currentItems.getFirst())) {
            throw new TransferFailure("TRANSFER_STATE_CHANGED", 409);
        }
        var item = currentItems.getFirst();
        assets.snapshot(item.assetId(), item.assetVersion());
        active(item);
        db.update("UPDATE fams_transfer_item SET item_status='READY',destination=NULL,"
                + "delivery_evidence=NULL,delivered_at=NULL,receipt_deadline_at=NULL,"
                + "version=version+1 WHERE id=?", item.id());
        db.update("UPDATE fams_transfer SET decided_by=NULL,decision_reason=NULL,decided_at=NULL,"
                + "approved_version=NULL,processor_account_id=NULL WHERE id=?", id);
        submit(id);
    }

    private boolean lossSourced(Item item) {
        return json.readTree(item.parameterSnapshotJson()).has("lossRecovery");
    }

    private void endWithoutFulfillment(Item item) {
        if (lossSourced(item)) {
            lock(item);
        } else {
            release(item);
        }
    }

    @Transactional(
            propagation = Propagation.REQUIRED,
            isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class)
    public TransferViews.Detail decide(
            Actor actor, long id, long version, String key, TransferController.Decision input) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.ASSET_ADMIN);
        var request = request(id);
        String hash = digest("decision:" + id + ":" + version, input);
        var replay = replay(current, "decision", key, hash, TransferViews.Detail.class);
        if (replay != null) {
            return replay;
        }
        version(request.version(), version);
        state(request, "PENDING_APPROVAL");
        for (var item : items(id)) {
            if (input.approved()) {
                active(item);
            } else {
                endWithoutFulfillment(item);
            }
        }
        db.update(
                "UPDATE fams_transfer SET"
                    + " decided_by=?,decision_reason=?,decided_at=?,approved_version=? WHERE id=?",
                current.id(),
                input.reason(),
                now(),
                input.approved() ? version : null,
                id);
        updateState(id, input.approved() ? "WAITING_WAREHOUSE_CLAIM" : "REJECTED");
        closeTodos(id);
        if (input.approved()) {
            todo(id, "EXECUTION", "WAREHOUSE_OPERATOR", null);
        }
        event(
                actor,
                current,
                id,
                null,
                input.approved() ? "TRANSFER_APPROVED" : "TRANSFER_REJECTED",
                input);
        LOG.info("Transfer request {} decision recorded by actor {}.", id, actor.id());
        return finish(current, "decision", key, hash, detail(request(id)));
    }

    @Transactional(
            propagation = Propagation.REQUIRED,
            isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class)
    public TransferViews.Detail physical(
            Actor actor,
            long id,
            long itemId,
            long version,
            String key,
            String action,
            TransferController.Physical input) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.WAREHOUSE_OPERATOR);
        var request = request(id);
        processor(current, request);
        String hash = digest(action + ":" + id + ":" + itemId + ":" + version, input);
        var replay = replay(current, action, key, hash, TransferViews.Detail.class);
        if (replay != null) {
            return replay;
        }
        version(request.version(), version);
        executable(request);
        var item = item(itemId);
        belongs(item, id);
        version(item.version(), input.itemVersion());
        var original = source(item);
        lock(item);
        handover.observedCode(item.assetId(), input.observedCode());
        switch (action) {
            case "deliver" -> {
                deliverForReceipt(item, input, itemId);
            }
            case "verify" -> {
                verifyDestination(item, original, input, request, current);
            }
            case "cancel" -> {
                itemState(item, "READY");
                cancelItem(item);
            }
            case "recovery" -> {
                if (!List.of("DELIVERED", "REFUSED").contains(item.itemStatus())) {
                    throw new TransferFailure("TRANSFER_ITEM_CHANGED", 409);
                }
                db.update(
                        "UPDATE fams_transfer_item SET"
                                + " item_status='RECOVERY_PENDING',version=version+1 WHERE id=?",
                        itemId);
            }
            case "recover" -> {
                itemState(item, "RECOVERY_PENDING");
                if (!Boolean.TRUE.equals(input.physicalReturned())) {
                    throw new TransferFailure("TRANSFER_PHYSICAL_RECOVERY_REQUIRED", 400);
                }
                cancelItem(item);
            }
            default -> throw new TransferFailure("TRANSFER_ACTION_INVALID", 400);
        }
        db.update(
                "UPDATE fams_transfer_receipt_grant SET consumed_at=? WHERE item_id=? AND"
                        + " consumed_at IS NULL",
                now(),
                itemId);
        event(
                actor,
                current,
                id,
                itemId,
                "TRANSFER_" + action.toUpperCase(java.util.Locale.ROOT),
                input);
        aggregate(id);
        LOG.info("Transfer item {} physical action {} executed.", itemId, action);
        return finish(current, action, key, hash, detail(request(id)));
    }

    private void deliverForReceipt(TransferReadRepository.Item item, TransferController.Physical input,
            long itemId) {
        itemState(item, "READY");
        active(item);
        if (!item.receiptRequired()) {
            throw new TransferFailure("TRANSFER_SITE_VERIFICATION_REQUIRED", 409);
        }
        var parameters = json.readTree(item.parameterSnapshotJson());
        long days = parameters.path("handoverAcceptanceDeadlineNaturalDays").asLong(3);
        var deliveredAt = clock.instant();
        var deadline =
                receiptDeadline(
                        deliveredAt,
                        parameters.path("timezone").asText("Asia/Shanghai"),
                        days);
        db.update(
                "UPDATE fams_transfer_item SET"
                    + " item_status='DELIVERED',destination=?,delivery_evidence=?,delivered_at=?,"
                    + "receipt_deadline_at=?,version=version+1"
                    + " WHERE id=?",
                input.destination(),
                input.evidence(),
                Timestamp.from(deliveredAt),
                Timestamp.from(deadline),
                itemId);
    }

    private void verifyDestination(TransferReadRepository.Item item, AssetTransferPort.Snapshot original,
            TransferController.Physical input, TransferReadRepository.Summary request,
            RequisitionActorContext.Current current) {
        itemState(item, "READY");
        active(item);
        if (item.receiptRequired()) {
            throw new TransferFailure("TRANSFER_ACTUAL_RECEIVER_REQUIRED", 409);
        }
        var target = target(item);
        if (!Objects.equals(original.storageWarehouseId(), target.warehouseId())
                && (input.actualReceiver() == null
                        || input.actualReceiver().isBlank()
                        || input.receivedAt() == null
                        || input.receivedAt().isAfter(clock.instant())
                        || input.receivedAt()
                                .isBefore(instant(request.createdAt())))) {
            throw new TransferFailure("TRANSFER_DESTINATION_RECEIPT_REQUIRED", 400);
        }
        complete(current, item);
    }

    @Transactional(propagation = Propagation.REQUIRED, isolation = Isolation.READ_COMMITTED)
    public TransferViews.Page<TransferViews.PendingReceipt> pending(Actor actor, int page, int size, Long itemId) {
        var current = actors.revalidateLocked(actor);
        var rows = reads.pending(current.employeeId(), itemId, page, size);
        LOG.debug("Pending transfer receipts requested page {} size {}.", page, size);
        return new TransferViews.Page<>(
                rows.items().stream().map(TransferViews::pendingReceipt).toList(), rows.total(), page, size);
    }

    @Transactional(
            propagation = Propagation.REQUIRED,
            isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class)
    public TransferViews.Grant grant(Actor actor, long itemId) {
        var current = actors.revalidateLocked(actor);
        var request = request(reads.itemRequestId(itemId));
        executable(request);
        var item = item(itemId);
        receiver(current, item);
        itemState(item, "DELIVERED");
        active(item);
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        db.update(
                "INSERT INTO fams_transfer_receipt_grant"
                    + " (item_id,item_version,account_id,auth_epoch,"
                    + "authorization_version,token_sha256,issued_at,expires_at)"
                    + " VALUES (?,?,?,?,?,?,?,?)",
                itemId,
                item.version(),
                current.id(),
                actor.authEpoch(),
                actor.authorizationVersion(),
                sha(token),
                now(),
                Timestamp.from(clock.instant().plusSeconds(300)));
        LOG.debug("Transfer receipt grant requested item {}.", itemId);
        return new TransferViews.Grant(
                token,
                Long.toString(itemId),
                item.version(),
                request.version(),
                clock.instant().plusSeconds(300).toString());
    }

    @Transactional(
            propagation = Propagation.REQUIRED,
            isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class)
    public TransferViews.Item receipt(
            Actor actor,
            long itemId,
            long version,
            String key,
            String action,
            TransferController.Receipt input) {
        var current = actors.revalidateLocked(actor);
        long id = reads.itemRequestId(itemId);
        var request = request(id);
        var item = item(itemId);
        receiver(current, item);
        String hash = digest(action + ":" + itemId + ":" + version, input);
        var replay = replay(current, action, key, hash, TransferViews.Item.class);
        if (replay != null) {
            return replay;
        }
        version(request.version(), version);
        executable(request);
        itemState(item, "DELIVERED");
        active(item);
        var grants = reads.lockedGrantIds(new GrantLookup(sha(input.grant()), itemId, current.id(),
                item.version(), actor.authEpoch(), actor.authorizationVersion(), now()));
        if (grants.size() != 1) {
            throw new TransferFailure("TRANSFER_GRANT_INVALID", 409);
        }
        if (!Boolean.TRUE.equals(input.physicalChecked())) {
            throw new TransferFailure("TRANSFER_PHYSICAL_CHECK_REQUIRED", 400);
        }
        if ("receive".equals(action)) {
            handover.observedCode(item.assetId(), input.observedCode());
            complete(current, item);
        } else {
            if (input.reason() == null || input.reason().isBlank()) {
                throw new TransferFailure("TRANSFER_REFUSAL_REASON_REQUIRED", 400);
            }
            db.update(
                    "UPDATE fams_transfer_item SET item_status='REFUSED',version=version+1 WHERE"
                            + " id=?",
                    itemId);
        }
        db.update(
                "UPDATE fams_transfer_receipt_grant SET consumed_at=? WHERE id=?",
                now(),
                grants.getFirst());
        event(
                actor,
                current,
                id,
                itemId,
                "TRANSFER_" + action.toUpperCase(java.util.Locale.ROOT),
                Map.of(
                        "physicalChecked",
                        true,
                        "reason",
                        input.reason() == null ? "" : input.reason()));
        aggregate(id);
        LOG.info("Transfer item {} receipt action {} confirmed.", itemId, action);
        return finish(current, action, key, hash, TransferViews.item(json, item(itemId)));
    }

    TransferViews.TargetChangeContext targetChangeContext(Actor actor, long id, long itemId) {
        var current = actors.revalidateLocked(actor);
        var request = request(id);
        if (!current.has(Role.ASSET_ADMIN)) {
            role(current, Role.WAREHOUSE_OPERATOR);
            processor(current, request);
        }
        executable(request);
        var item = item(itemId);
        targetChangeStage(id, item);
        var source = source(item);
        lock(item);
        if (request.processorAccountId() == null) { throw new TransferFailure("TRANSFER_NOT_PROCESSOR", 409); }
        long lockVersion = reads.lockedAssetVersion(item);
        LOG.debug("Target change context requested request {} item {}.", id, itemId);
        return new TransferViews.TargetChangeContext(
                "TRANSFER",
                Long.toString(id),
                Long.toString(itemId),
                request.version(),
                request.approvedVersion(),
                item.version(),
                item.itemStatus(),
                Long.toString(item.assetId()),
                item.assetVersion(),
                source.assetCode(),
                request.processorAccountId().toString(),
                request.ownershipVersion(),
                lockVersion,
                TransferViews.targetWire(target(item)),
                TransferViews.sourceView(source),
                TransferViews.physical(item));
    }

    void validateChangedTarget(long id, long itemId, AssetTransferPort.Target target) {
        executable(request(id));
        var item = item(itemId);
        targetChangeStage(id, item);
        var source = source(item);
        lock(item);
        assets.validateTarget(source, target);
    }

    void applyChangedTarget(Actor actor, long id, long itemId, AssetTransferPort.Target target,
            String observedCode, long proposal) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.ASSET_ADMIN);
        targetChangeContext(actor, id, itemId);
        validateChangedTarget(id, itemId, target);
        var item = item(itemId);
        var source = source(item);
        var normalized = assets.validateTarget(source, target);
        handover.observedCode(item.assetId(), observedCode);
        boolean receipt = !"READY".equals(item.itemStatus()) || receiptRequired(source, normalized);
        db.update("UPDATE fams_transfer_item SET target_snapshot_json=?,receiver_employee_id=?,receipt_required=?,"
                + "item_status=?,version=version+1 WHERE id=?", json.writeValueAsString(targetChangeTarget(target)),
                receipt ? target.employeeId() : null, receipt,
                "REFUSED".equals(item.itemStatus()) ? "DELIVERED" : item.itemStatus(), itemId);
        db.update("UPDATE fams_transfer_receipt_grant SET consumed_at=? WHERE item_id=? AND consumed_at IS NULL",
                now(), itemId);
        event(actor, current, id, itemId, "TRANSFER_TARGET_CHANGED", Map.of("proposalId", Long.toString(proposal),
                "beforeTarget", json.readTree(item.targetSnapshotJson()),
                "target", targetChangeTarget(target), "physicalDestination",
                Objects.toString(item.destination(), "")));
        aggregate(id);
        LOG.info("Transfer item {} target changed by actor {}.", itemId, actor.id());
    }

    private void targetChangeStage(long id, Item item) {
        if (item.requestId() != id) { throw new TransferFailure("TRANSFER_ITEM_NOT_FOUND", 404); }
        if (!List.of("READY", "DELIVERED", "REFUSED").contains(item.itemStatus())) {
            throw new TransferFailure("TARGET_CHANGE_PHYSICAL_STAGE_INVALID", 409);
        }
    }

    static TransferViews.TargetWire targetChangeTarget(AssetTransferPort.Target target) {
        return TransferViews.targetWire(target);
    }

    ProxyViews.TransferSnapshot proxySnapshot(Actor actor, long id, long itemId, boolean executing) {
        var current = actors.revalidateLocked(actor);
        var request = request(id);
        if (executing) {
            role(current, Role.WAREHOUSE_OPERATOR);
            processor(current, request);
        } else {
            role(current, Role.ASSET_ADMIN);
        }
        executable(request);
        var item = item(itemId);
        if (item.requestId() != id) {
            throw new TransferFailure("TRANSFER_ITEM_NOT_FOUND", 404);
        }
        itemState(item, "DELIVERED");
        if (!item.receiptRequired() || item.receiverEmployeeId() == null) {
            throw new TransferFailure("TRANSFER_PROXY_RECEIPT_NOT_REQUIRED", 409);
        }
        var source = source(item);
        lock(item);
        var target = assets.validateTarget(source, target(item));
        long lockVersion = reads.lockedAssetVersion(item);
        LOG.debug("Proxy transfer snapshot requested request {} item {}.", id, itemId);
        return new ProxyViews.TransferSnapshot(
                "TRANSFER",
                Long.toString(id),
                Long.toString(itemId),
                "TRANSFER-" + id,
                request.version(),
                request.approvedVersion(),
                item.version(),
                Long.toString(item.assetId()),
                item.assetVersion(),
                source.assetCode(),
                item.receiverEmployeeId().toString(),
                target.custodyType(),
                request.processorAccountId().toString(),
                request.ownershipVersion(),
                lockVersion,
                json.readTree(item.sourceSnapshotJson()),
                json.readTree(item.targetSnapshotJson()),
                json.readTree(item.parameterSnapshotJson()));
    }

    ProxyViews.TransferReceiptResult proxyReceipt(Actor actor, long id, long itemId,
            ProxyViews.ProxySnapshot expected, String observedCode, long confirmation) {
        var snapshot = proxySnapshot(actor, id, itemId, true);
        // Text round-trip normalizes integral node widths and keeps the pre-JAVA-04 comparison
        // semantics verbatim: the expected snapshot arrives from stored/HTTP JSON, where small
        // numbers deserialize as Integer while the typed snapshot carries long components.
        if (!json.readTree(json.writeValueAsString(snapshot)).equals(
                json.readTree(json.writeValueAsString(expected)))) {
            throw new TransferFailure("PROXY_RECEIPT_SCOPE_CHANGED", 409);
        }
        var current = actors.revalidateLocked(actor);
        var item = item(itemId);
        String observed = handover.observedCode(item.assetId(), observedCode);
        complete(current, item);
        db.update("UPDATE fams_transfer_receipt_grant SET consumed_at=?"
                + " WHERE item_id=? AND consumed_at IS NULL", now(), itemId);
        event(actor, current, id, itemId, "TRANSFER_PROXY_RECEIVED",
                Map.of("confirmationId", Long.toString(confirmation), "observedCode", observed));
        aggregate(id);
        LOG.info("Proxy receipt recorded for transfer item {} by actor {}.", itemId, actor.id());
        return new ProxyViews.TransferReceiptResult(
                Long.toString(confirmation), Long.toString(id), Long.toString(itemId),
                "RECEIVED", observed, item.receiverEmployeeId().toString());
    }

    static Instant receiptDeadline(Instant delivery, String timezone, long days) {
        if (days < 1 || days > 365) {
            throw new TransferFailure("TRANSFER_PARAMETER_INVALID", 409);
        }
        return delivery.atZone(java.time.ZoneId.of(timezone)).plusDays(days).toInstant();
    }

    private void complete(Current current, Item item) {
        var after =
                assets.complete(
                        item.assetId(),
                        item.assetVersion(),
                        target(item),
                        current.id(),
                        item.requestId(),
                        clock.instant());
        db.update(
                "UPDATE fams_transfer_item SET"
                    + " item_status='COMPLETED',completed_at=?,completed_by=?,after_snapshot_json=?,version=version+1"
                    + " WHERE id=?",
                now(),
                current.id(),
                json.writeValueAsString(after),
                item.id());
        release(item);
    }

    private void cancelItem(Item item) {
        db.update(
                "UPDATE fams_transfer_item SET item_status='CANCELLED',version=version+1 WHERE"
                        + " id=?",
                item.id());
        endWithoutFulfillment(item);
    }

    private void aggregate(long id) {
        var items = items(id);
        long done =
                items.stream().filter(row -> "COMPLETED".equals(row.itemStatus())).count();
        long cancelled =
                items.stream().filter(row -> "CANCELLED".equals(row.itemStatus())).count();
        long pending =
                items.stream()
                        .filter(
                                row ->
                                        List.of("DELIVERED", "REFUSED", "RECOVERY_PENDING")
                                                .contains(row.itemStatus()))
                        .count();
        String state =
                done + cancelled == items.size()
                        ? (done == 0
                                ? "CANCELLED"
                                : cancelled == 0 ? "COMPLETED" : "PARTIALLY_COMPLETED")
                        : pending > 0 ? "WAITING_HANDOVER" : "PROCESSING";
        updateState(id, state);
        if (done + cancelled == items.size()) {
            closeTodos(id);
        }
    }

    private TransferViews.Detail detail(Summary request) {
        long id = request.id();
        var rows = items(id);
        var items = rows.stream().map(row -> TransferViews.item(json, row)).toList();
        var events = reads.events(id).stream().map(row -> TransferViews.event(json, row)).toList();
        long sourceGroups =
                items.stream()
                        .map(i -> i.sourceSnapshot().path("current_location_id").asText())
                        .distinct()
                        .count();
        long targetGroups =
                rows.stream()
                        .map(i -> target(i).warehouseId() + ":" + target(i).locationId())
                        .distinct()
                        .count();
        return TransferViews.detail(request, items, events, sourceGroups, targetGroups);
    }

    private AssetTransferPort.Snapshot source(Item item) {
        return assets.snapshot(item.assetId(), item.assetVersion());
    }

    @Transactional(propagation = Propagation.REQUIRED, isolation = Isolation.READ_COMMITTED)
    public TransferViews.ReassignmentSnapshot reassignment(Actor actor, long id) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.ASSET_ADMIN);
        var row = request(id);
        executable(row);
        var checks = reassignmentItems(id);
        var operators = reads.operators(row.processorAccountId());
        var declared = reads.unavailabilityReason(id, row.ownershipVersion(), row.processorAccountId());
        LOG.debug("Transfer reassignment snapshot requested id {}.", id);
        return new TransferViews.ReassignmentSnapshot(
                Long.toString(id),
                row.version(),
                row.ownershipVersion(),
                row.processorAccountId().toString(),
                checks.stream().map(check -> TransferViews.item(json, check.item(), check.lockVersion())).toList(),
                operators.stream().map(TransferViews::operator).toList(),
                declared);
    }

    @Transactional(
            propagation = Propagation.REQUIRED,
            isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class)
    public TransferViews.Detail reassign(Actor actor, long id, long version, String key,
            TransferController.Reassignment input) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.ASSET_ADMIN);
        String hash = digest("reassign:" + id + ":" + version, input);
        var previous = replay(current, "reassign", key, hash, TransferViews.Detail.class);
        if (previous != null) { return previous; }
        // Lock the target account before the business row, as ordinary execution does.
        var account = reads.lockedAccount(input.processorAccountId());
        if (account == null || !"ENABLED".equals(account.status()) || account.initialPasswordRequired()
                || !reads.hasLockedWarehouseRole(input.processorAccountId(), account.employeeId())) {
            throw new TransferFailure("TRANSFER_PROCESSOR_INVALID", 409);
        }
        var row = request(id);
        version(row.version(), version);
        executable(row);
        long oldProcessor = row.processorAccountId();
        if (oldProcessor == input.processorAccountId()
                || row.ownershipVersion() != input.ownershipVersion()) {
            throw new TransferFailure("TRANSFER_OWNERSHIP_CHANGED", 409);
        }
        if (!Boolean.TRUE.equals(input.unsynchronizedResultsChecked())) {
            throw new TransferFailure("TRANSFER_REASSIGNMENT_CHECK_REQUIRED", 400);
        }
        var checks = reassignmentItems(id);
        if (input.items().size() != checks.size()
                || input.items().stream().map(TransferController.ReassignmentItem::id)
                    .distinct().count() != checks.size()) {
            throw new TransferFailure("TRANSFER_REASSIGNMENT_SNAPSHOT_CHANGED", 409);
        }
        for (var check : checks) {
            var submitted = input.items().stream()
                    .filter(i -> i.id() == check.item().id()).findFirst().orElseThrow(
                            () -> new TransferFailure("TRANSFER_REASSIGNMENT_SNAPSHOT_CHANGED", 409));
            if (submitted.version() != check.item().version()
                    || !submitted.status().equals(check.item().itemStatus())
                    || submitted.lockVersion() != check.lockVersion()) {
                throw new TransferFailure("TRANSFER_REASSIGNMENT_SNAPSHOT_CHANGED", 409);
            }
        }
        db.update("UPDATE fams_transfer SET processor_account_id=?,ownership_version=ownership_version+1,"
                + "version=version+1,updated_at=? WHERE id=?", input.processorAccountId(), now(), id);
        db.update("UPDATE fams_todo SET assignee_account_id=? WHERE business_type='TRANSFER'"
                + " AND business_id=? AND pool_type='WAREHOUSE_OPERATOR' AND closed_at IS NULL",
                input.processorAccountId(), id);
        db.update("""
                UPDATE fams_todo SET todo_status='CLOSED',closed_at=?
                WHERE business_type='TRANSFER' AND business_id=? AND todo_type='REASSIGNMENT_REQUIRED'
                    AND active_guard=1
                """, now(), id);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("previousProcessorAccountId", Long.toString(oldProcessor));
        detail.put("processorAccountId", Long.toString(input.processorAccountId()));
        detail.put("ownershipVersionBefore", input.ownershipVersion());
        detail.put("ownershipVersionAfter", input.ownershipVersion() + 1);
        detail.put("reason", input.reason());
        detail.put("evidence", input.evidence());
        detail.put("unsynchronizedResultsChecked", true);
        detail.put("items", checks.stream()
                .map(check -> TransferViews.item(json, check.item(), check.lockVersion())).toList());
        event(actor, current, id, null, "CONTROLLED_REASSIGNMENT", detail);
        LOG.info("Transfer request {} reassigned by actor {}.", id, actor.id());
        return finish(current, "reassign", key, hash, detail(request(id)));
    }

    @Transactional(
            propagation = Propagation.REQUIRED,
            isolation = Isolation.READ_COMMITTED,
            rollbackFor = Exception.class)
    public TransferViews.UnavailableReceipt declareUnavailable(Actor actor, long id, long version, String key,
            TransferController.Unavailability input) {
        var current = actors.revalidateLocked(actor);
        role(current, Role.WAREHOUSE_OPERATOR);
        var row = request(id);
        processor(current, row);
        String reason = input.reason().strip();
        String operation = "declareUnavailable";
        String hash = digest(operation + ":" + id + ":" + version, Map.of(
                "ownershipVersion", input.ownershipVersion(), "reason", reason));
        var previous = replay(current, operation, key, hash, TransferViews.UnavailableReceipt.class);
        if (previous != null) { return previous; }
        version(row.version(), version);
        executable(row);
        if (row.ownershipVersion() != input.ownershipVersion()) {
            throw new TransferFailure("TRANSFER_OWNERSHIP_CHANGED", 409);
        }
        String todoId = Long.toString(reads.lockedExecutionTodo(id, current.id()));
        String declared = reads.unavailabilityReason(id, input.ownershipVersion(), current.id());
        if (declared == null) {
            db.update("""
                    INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,
                        resource_id,before_version,after_version,occurred_at,detail_json)
                    VALUES (?,?,'WAREHOUSE_OPERATOR','TRANSFER_PROCESSOR_UNAVAILABLE','TRANSFER',?,?,?,?,?)
                    """, actor.requestId().toString(), current.id(), id, version, version, now(),
                    json.writeValueAsString(Map.of("todoId", todoId, "reason", reason,
                            "ownershipVersion", input.ownershipVersion())));
        } else if (!reason.equals(declared)) {
            throw new TransferFailure("TRANSFER_UNAVAILABILITY_ALREADY_RECORDED", 409);
        }
        db.update("""
                INSERT INTO fams_todo (pool_type,business_type,business_id,todo_type,todo_status,opened_at)
                VALUES ('ASSET_ADMIN','TRANSFER',?,'REASSIGNMENT_REQUIRED','OPEN',?)
                ON DUPLICATE KEY UPDATE id=fams_todo.id
                """, id, now());
        LOG.info("Transfer request {} marked unavailable by actor {}.", id, actor.id());
        return finish(current, operation, key, hash,
                new TransferViews.UnavailableReceipt(Long.toString(id), version, true));
    }

    private List<ReassignmentItem> reassignmentItems(long id) {
        var checks = new ArrayList<ReassignmentItem>();
        for (var item : items(id)) {
            if (List.of("COMPLETED", "CANCELLED").contains(item.itemStatus())) {
                continue;
            }
            var locks = reads.lockedAssetVersions(item);
            if (locks.size() != 1) {
                throw new TransferFailure("TRANSFER_LOCK_CHANGED", 409);
            }
            checks.add(new ReassignmentItem(item, locks.getFirst()));
        }
        if (checks.isEmpty()) {
            throw new TransferFailure("TRANSFER_STATE_CHANGED", 409);
        }
        return checks;
    }

    private record ReassignmentItem(Item item, long lockVersion) {}

    private AssetTransferPort.Target target(Item item) {
        return json.readValue(
                item.targetSnapshotJson(), AssetTransferPort.Target.class);
    }

    private void active(Item item) {
        var source = source(item);
        lock(item);
        assets.validateTarget(source, target(item));
    }

    private void lock(Item item) {
        if (reads.lockedAssetIds(item).size() != 1) {
            throw new TransferFailure("TRANSFER_LOCK_CHANGED", 409);
        }
    }

    private void release(Item item) {
        if (db.update(
                        "UPDATE fams_asset_business_lock SET"
                            + " released_at=?,release_reason='TRANSFER_TERMINAL',lock_version=lock_version+1"
                            + " WHERE asset_id=? AND business_type='TRANSFER' AND business_id=? AND"
                            + " business_item_id=? AND released_at IS NULL",
                        now(),
                        item.assetId(),
                        item.requestId(),
                        item.id())
                != 1) {
            throw new TransferFailure("TRANSFER_LOCK_CHANGED", 409);
        }
    }

    private boolean receiptRequired(AssetTransferPort.Snapshot source, AssetTransferPort.Custody target) {
        return !"STORAGE".equals(source.custodyType())
                && (!Objects.equals(source.owningOrganizationId(), target.owningOrganizationId())
                        || !Objects.equals(source.usingOrganizationId(), target.usingOrganizationId())
                        || !Objects.equals(source.custodyType(), target.custodyType())
                        || !Objects.equals(source.responsibleEmployeeId(), target.responsibleEmployeeId())
                        || !Objects.equals(
                                source.departmentResponsibleEmployeeId(),
                                target.departmentResponsibleEmployeeId()));
    }

    private void sourceAllowed(Current current, AssetTransferPort.Snapshot source) {
        if (current.globalApplicant()) {
            return;
        }
        Long owner = source.responsibleEmployeeId();
        if (owner == null) {
            owner = source.departmentResponsibleEmployeeId();
        }
        if (!(owner != null && owner.longValue() == current.employeeId())
                && !(current.has(Role.DEPARTMENT_ASSET_MANAGER)
                        && source.usingOrganizationId() != null
                        && source.usingOrganizationId().longValue() == current.organizationId())) {
            throw new TransferFailure("TRANSFER_SOURCE_FORBIDDEN", 403);
        }
    }

    private void receiver(Current current, Item item) {
        if (!Objects.equals(item.receiverEmployeeId(), current.employeeId())) {
            throw new TransferFailure("TRANSFER_RECEIPT_NOT_FOUND", 404);
        }
    }

    private void visible(Current current, Summary request) {
        if (!current.globalApplicant() && request.creatorAccountId() != current.id()) {
            throw new TransferFailure("TRANSFER_NOT_FOUND", 404);
        }
    }

    private void creator(Current current, Summary request) {
        if (request.creatorAccountId() != current.id()) {
            throw new TransferFailure("TRANSFER_FORBIDDEN", 403);
        }
    }

    private void processor(Current current, Summary request) {
        if (request.processorAccountId() == null
                || request.processorAccountId() != current.id()) {
            throw new TransferFailure("TRANSFER_NOT_PROCESSOR", 409);
        }
    }

    private void role(Current current, Role role) {
        if (!current.has(role)) {
            throw new TransferFailure("TRANSFER_FORBIDDEN", 403);
        }
    }

    private void version(long observedVersion, long version) {
        if (observedVersion != version) {
            throw new TransferFailure("TRANSFER_VERSION_CONFLICT", 409);
        }
    }

    private void state(Summary request, String state) {
        if (!state.equals(request.requestStatus())) {
            throw new TransferFailure("TRANSFER_STATE_CHANGED", 409);
        }
    }

    private void itemState(Item item, String state) {
        if (!state.equals(item.itemStatus())) {
            throw new TransferFailure("TRANSFER_ITEM_CHANGED", 409);
        }
    }

    private void executable(Summary request) {
        if (request.approvedVersion() == null
                || !List.of("PROCESSING", "WAITING_HANDOVER")
                        .contains(request.requestStatus())) {
            throw new TransferFailure("TRANSFER_NOT_APPROVED", 409);
        }
    }

    private void updateState(long id, String state) {
        db.update(
                "UPDATE fams_transfer SET request_status=?,version=version+1,updated_at=? WHERE"
                        + " id=?",
                state,
                now(),
                id);
    }

    private Summary request(long id) {
        return reads.lockedRequest(id);
    }

    private Item item(long id) {
        return reads.lockedItem(id);
    }

    private List<Item> items(long id) {
        return reads.lockedItems(id);
    }

    private void belongs(Item item, long id) {
        if (item.requestId() != id) {
            throw new TransferFailure("TRANSFER_ITEM_NOT_FOUND", 404);
        }
    }

    private long lastId() {
        return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }

    private Instant instant(LocalDateTime value) {
        return value.toInstant(ZoneOffset.UTC);
    }

    private void todo(long id, String type, String pool, Long owner) {
        db.update(
                "INSERT INTO fams_todo"
                    + " (pool_type,assignee_account_id,business_type,business_id,todo_type,todo_status,opened_at)"
                    + " VALUES (?,?,'TRANSFER',?,?,'OPEN',?)",
                pool,
                owner,
                id,
                type,
                now());
    }

    private void closeTodos(long id) {
        db.update(
                "UPDATE fams_todo SET todo_status='CLOSED',closed_at=? WHERE"
                        + " business_type='TRANSFER' AND business_id=? AND closed_at IS NULL",
                now(),
                id);
    }

    private void event(
            Actor actor, Current current, long id, Long item, String type, Object detail) {
        db.update(
                "INSERT INTO fams_transfer_event"
                    + " (request_id,item_id,event_type,actor_account_id,occurred_at,detail_json)"
                    + " VALUES (?,?,?,?,?,?)",
                id,
                item,
                type,
                current.id(),
                now(),
                json.writeValueAsString(detail));
        db.update(
                "INSERT INTO fams_audit_event"
                    + " (request_id,actor_account_id,actor_role,action,resource_type,"
                    + "resource_id,occurred_at,detail_json)"
                    + " VALUES (?,?,?,?,'TRANSFER',?,?,?)",
                actor.requestId().toString(),
                current.id(),
                current.roles().stream().map(Enum::name).sorted().findFirst().orElseThrow(),
                type,
                id,
                now(),
                json.writeValueAsString(detail));
    }

    private <T extends TransferViews.Reply> T replay(
            Current current, String action, String key, String hash, Class<T> type) {
        var row = reads.lockedReceipt(current.id(), "transfer:" + action, key);
        if (row == null) {
            return null;
        }
        if (!instant(row.expiresAt()).isAfter(clock.instant())) {
            db.update("DELETE FROM fams_idempotency_record WHERE id=?", row.id());
            return null;
        }
        if (!hash.equals(row.payloadSha256())) {
            throw new TransferFailure("TRANSFER_IDEMPOTENCY_CONFLICT", 409);
        }
        return json.readValue(row.responseBodyJson(), type);
    }

    private <T extends TransferViews.Reply> T finish(
            Current current, String action, String key, String hash, T result) {
        db.update(
                "INSERT INTO fams_idempotency_record"
                    + " (actor_account_id,operation_id,idempotency_key,payload_sha256,result_status,"
                    + "http_status,response_body_json,resource_type,resource_id,"
                    + "resource_version,created_at,completed_at,expires_at)"
                    + " VALUES (?,?,?,?,'SUCCEEDED',200,?,?,?,?,?,?,?)",
                current.id(),
                "transfer:" + action,
                key,
                hash,
                json.writeValueAsString(result),
                result instanceof TransferViews.Item ? "TRANSFER_ITEM" : "TRANSFER",
                result.id(),
                result.version(),
                now(),
                now(),
                Timestamp.from(clock.instant().plusSeconds(86400)));
        return result;
    }

    private String digest(String prefix, Object value) {
        return sha(prefix + "\n" + json.writeValueAsString(value));
    }

    private String sha(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
