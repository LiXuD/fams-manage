package com.fams.requisition;

import com.fams.attachment.AttachmentStorage;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.persistence.StoredFingerprint;
import com.fams.proxy.ProxyReceiptPort;
import com.fams.proxy.ProxyViews;
import com.fams.proxy.ProxyViews.ConfirmationRow;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable signed evidence authorizes one physical receipt, never an automatic timeout receipt.
 */
@Service
@Profile("fams-product")
class RequisitionProxyConfirmationService {

    private static final Logger LOG = LoggerFactory.getLogger(RequisitionProxyConfirmationService.class);

    private final JdbcTemplate db;

    private final ProxyConfirmationRepository repository;

    private final RequisitionActorContext actors;

    private final Map<String, ProxyReceiptPort> businesses;

    private final ObjectMapper json;

    private final Clock clock;

    private final ObjectProvider<AttachmentStorage> storage;

    RequisitionProxyConfirmationService(
            JdbcTemplate db,
            ProxyConfirmationRepository repository,
            RequisitionActorContext actors,
            List<ProxyReceiptPort> businesses,
            ObjectMapper json,
            Clock clock,
            ObjectProvider<AttachmentStorage> storage) {
        this.db = db;
        this.repository = repository;
        this.actors = actors;
        this.businesses = businesses.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                ProxyReceiptPort::businessType, value -> value));
        this.json = json;
        this.clock = clock;
        this.storage = storage;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProxyViews.ProxySnapshot context(Actor actor, String businessType, long request, long item) {
        LOG.debug("Reading proxy confirmation context actor={} businessType={} request={} item={}",
                actor.id(), businessType, request, item);
        return business(businessType).snapshot(actor, request, item, true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProxyViews.ConfirmationPage list(Actor actor, int page, int size) {
        LOG.debug("Listing proxy confirmations actor={} page={} size={}", actor.id(), page, size);
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN) && !current.has(Role.WAREHOUSE_OPERATOR)) {
            throw RequisitionFailure.forbidden();
        }
        String predicate =
                current.has(Role.ASSET_ADMIN)
                ? "business_type IN ('REQUISITION','TRANSFER','REPAIR') AND"
                + " (confirmation_status<>'DRAFT' OR creator_account_id="
                + current.id() + ")"
                : "business_type IN ('REQUISITION','TRANSFER','REPAIR') AND (creator_account_id="
                + current.id()
                + " OR (business_type='REQUISITION' AND EXISTS (SELECT 1 FROM fams_requisition_ownership o WHERE"
                + " o.request_id=fams_proxy_confirmation.business_id AND"
                + " o.archived_at IS NULL AND o.processor_account_id="
                + current.id()
                + ")) OR (business_type='TRANSFER' AND EXISTS (SELECT 1 FROM fams_transfer t"
                + " WHERE t.id=fams_proxy_confirmation.business_id AND t.processor_account_id="
                + current.id()
                + ")) OR (business_type='REPAIR' AND EXISTS (SELECT 1 FROM fams_repair_request p"
                + " WHERE p.id=fams_proxy_confirmation.business_id AND p.processor_account_id="
                + current.id() + ")))";
        long total =
                Objects.requireNonNull(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM fams_proxy_confirmation WHERE " + predicate,
                                Long.class));
        var rows = repository.page(predicate, size, (page - 1) * size);
        return new ProxyViews.ConfirmationPage(
                rows.stream().map(row -> ProxyViews.confirmation(json, row)).toList(),
                page,
                size,
                total,
                current.has(Role.ASSET_ADMIN),
                current.has(Role.WAREHOUSE_OPERATOR));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProxyViews.Confirmation get(Actor actor, long id) {
        LOG.debug("Reading proxy confirmation actor={} confirmationId={}", actor.id(), id);
        var current = actors.revalidateLocked(actor);
        var row = row(id, false);
        reader(current, row);
        return ProxyViews.confirmation(json, row);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ProxyViews.Confirmation create(
            Actor actor, String key, RequisitionProxyConfirmationController.Draft input) {
        var current = role(actor, Role.WAREHOUSE_OPERATOR);
        String businessType = String.valueOf(input.snapshot().getOrDefault("businessType", "REQUISITION"));
        processor(current, businessType, input.businessId());
        var prior = replay(current, "createProxyConfirmation", key, input, ProxyViews.Confirmation.class);
        if (prior != null) {
            return prior;
        }
        var snapshot = business(businessType).snapshot(actor, input.businessId(), input.itemId(), true);
        same(snapshot, input.snapshot());
        verifyProxyEvidence(input, snapshot, businessType);
        Instant now = now();
        db.update(
                "INSERT INTO fams_proxy_confirmation"
                    + " (business_type,business_id,item_id,business_snapshot_json,evidence_metadata_json,"
                    + "previous_confirmation_id,observed_asset_code,actual_signer,actual_received_at,"
                    + "cannot_confirm_reason,contact_record,delegated_receipt,delegation_relationship,"
                    + "delegation_basis,evidence_kind,collection_method,manual_reason,creator_account_id,created_at,"
                    + "updated_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                businessType,
                input.businessId(),
                input.itemId(),
                json.writeValueAsString(snapshot),
                json.writeValueAsString(input),
                input.previousConfirmationId(),
                input.observedAssetCode(),
                input.actualSigner(),
                input.actualReceivedAt(),
                input.cannotConfirmReason(),
                input.contactRecord(),
                input.delegatedReceipt(),
                input.delegationRelationship(),
                input.delegationBasis(),
                input.evidenceKind(),
                input.collectionMethod(),
                input.manualReason(),
                current.id(),
                now,
                now);
        long id = Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
        audit(
                actor,
                Role.WAREHOUSE_OPERATOR,
                "PROXY_RECEIPT_DRAFTED",
                id,
                0,
                0,
                Map.of("snapshot", snapshot, "evidenceMetadata", input));
        LOG.info("Drafted proxy confirmation actor={} confirmationId={} businessType={} businessId={} itemId={}",
                current.id(), id, businessType, input.businessId(), input.itemId());
        return finish(current, "createProxyConfirmation", key, input, id,
                ProxyViews.confirmation(json, row(id, false)));
    }

    private void verifyProxyEvidence(RequisitionProxyConfirmationController.Draft input,
            ProxyViews.ProxySnapshot snapshot, String businessType) {
        if (!Boolean.TRUE.equals(input.targetOrAuthorizedProxyReceived())
                || input.actualReceivedAt().isAfter(clock.instant())
                || !Set.of("SIGNED_RECEIPT", "LOGISTICS_RECEIPT", "AUTHORIZED_PROXY")
                        .contains(input.evidenceKind())
                || !Set.of("SCAN_CONFIRMED", "CODE_CONFIRMED", "MANUAL_RECORD")
                        .contains(input.collectionMethod())
                || "MANUAL_RECORD".equals(input.collectionMethod())
                        && blank(input.manualReason())) {
            throw invalid("PROXY_RECEIPT_EVIDENCE_REQUIRED");
        }
        requireDelegation(input.delegatedReceipt(), input.evidenceKind(),
                input.delegationRelationship(), input.delegationBasis());
        if (!input.delegatedReceipt() && (input.actualSignerEmployeeId() == null
                || !input.actualSignerEmployeeId()
                        .toString()
                        .equals(snapshot.targetEmployeeId()))) {
            throw invalid("PROXY_RECEIPT_SIGNER_MISMATCH");
        }
        if (!input.observedAssetCode().equals(snapshot.assetCode())) {
            throw conflict("PROXY_RECEIPT_ASSET_MISMATCH");
        }
        if (input.previousConfirmationId() != null) {
            var previous = row(input.previousConfirmationId(), false);
            if (!businessType.equals(previous.businessType())
                    || previous.businessId() != input.businessId()
                    || previous.itemId() != input.itemId()) {
                throw conflict("PROXY_RECEIPT_PREVIOUS_MISMATCH");
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ProxyViews.Confirmation submit(Actor actor, long id, long version, String key) {
        var current = role(actor, Role.WAREHOUSE_OPERATOR);
        var hint = row(id, false);
        processor(current, hint.businessType(), hint.businessId());
        var payload = Map.of("id", id, "version", version);
        var prior = replay(current, "submitProxyConfirmation", key, payload, ProxyViews.Confirmation.class);
        if (prior != null) {
            return prior;
        }
        var row = lockedCurrent(actor, id, true);
        state(row, version, "DRAFT");
        if (row.creatorAccountId() != current.id()) {
            throw RequisitionFailure.forbidden();
        }
        var evidence = evidence(id);
        db.update(
                "UPDATE fams_proxy_confirmation SET"
                    + " confirmation_status='SUBMITTED',evidence_snapshot_json=?,submitted_at=?,"
                    + "version=version+1,updated_at=?"
                    + " WHERE id=?",
                json.writeValueAsString(evidence),
                now(),
                now(),
                id);
        audit(
                actor,
                Role.WAREHOUSE_OPERATOR,
                "PROXY_RECEIPT_SUBMITTED",
                id,
                version,
                version + 1,
                Map.of("evidence", evidence));
        LOG.info("Submitted proxy confirmation actor={} confirmationId={} version={}", current.id(), id, version);
        return finish(current, "submitProxyConfirmation", key, payload, id,
                ProxyViews.confirmation(json, row(id, false)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ProxyViews.Confirmation decision(
            Actor actor,
            long id,
            long version,
            String key,
            RequisitionProxyConfirmationController.Decision input) {
        var current = role(actor, Role.ASSET_ADMIN);
        var payload = Map.of("id", id, "version", version, "decision", input);
        var prior = replay(current, "decideProxyConfirmation", key, payload, ProxyViews.Confirmation.class);
        if (prior != null) {
            return prior;
        }
        var row = input.approved() ? lockedCurrent(actor, id, false) : row(id, true);
        state(row, version, "SUBMITTED");
        if (input.approved()) {
            if (!input.physicalEvidenceChecked() || !input.noDisputeChecked()) {
                throw invalid("PROXY_RECEIPT_APPROVAL_CHECK_REQUIRED");
            }
            frozen(row);
        }
        db.update(
                "UPDATE fams_proxy_confirmation SET"
                    + " confirmation_status=?,approver_account_id=?,decision_reason=?,decided_at=?,"
                    + "version=version+1,updated_at=?"
                    + " WHERE id=?",
                input.approved() ? "APPROVED" : "REJECTED",
                current.id(),
                input.reason(),
                now(),
                now(),
                id);
        audit(
                actor,
                Role.ASSET_ADMIN,
                input.approved() ? "PROXY_RECEIPT_APPROVED" : "PROXY_RECEIPT_REJECTED",
                id,
                version,
                version + 1,
                Map.of("decision", input));
        LOG.info("Decided proxy confirmation actor={} confirmationId={} approved={} version={}",
                current.id(), id, input.approved(), version);
        return finish(current, "decideProxyConfirmation", key, payload, id,
                ProxyViews.confirmation(json, row(id, false)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ProxyViews.Confirmation execute(Actor actor, long id, long version, String key) {
        var current = role(actor, Role.WAREHOUSE_OPERATOR);
        var hint = row(id, false);
        processor(current, hint.businessType(), hint.businessId());
        var payload = Map.of("id", id, "version", version);
        var prior = replay(current, "executeProxyConfirmation", key, payload, ProxyViews.Confirmation.class);
        if (prior != null) {
            return prior;
        }
        var row = lockedCurrent(actor, id, true);
        state(row, version, "APPROVED");
        frozen(row);
        var snapshot = json.readValue(row.businessSnapshotJson(), ProxyViews.ProxySnapshot.class);
        var result =
                business(row.businessType()).execute(
                        actor,
                        row.businessId(),
                        row.itemId(),
                        snapshot,
                        row.observedAssetCode(),
                        id,
                        executionEvidence(row));
        db.update(
                "UPDATE fams_proxy_confirmation SET"
                    + " confirmation_status='EXECUTED',executor_account_id=?,executed_at=?,"
                    + "execution_result_json=?,version=version+1,updated_at=?"
                    + " WHERE id=?",
                current.id(),
                now(),
                json.writeValueAsString(result),
                now(),
                id);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("result", result);
        detail.put("businessSnapshot", snapshot);
        detail.put("actualSigner", row.actualSigner());
        detail.put("submittedBy", Long.toString(row.creatorAccountId()));
        detail.put("approvedBy", row.approverAccountId().toString());
        detail.put("executedBy", Long.toString(current.id()));
        detail.put("evidence", json.readTree(row.evidenceSnapshotJson()));
        detail.put("metadata", json.readTree(row.evidenceMetadataJson()));
        audit(
                actor,
                Role.WAREHOUSE_OPERATOR,
                "PROXY_RECEIPT_EXECUTED",
                id,
                version,
                version + 1,
                detail);
        db.update(
                "INSERT INTO fams_business_result_notice"
                    + " (execution_type,execution_id,recipient_employee_id,business_type,"
                    + "business_id,item_id,content_json,created_at)"
                    + " VALUES ('PROXY_CONFIRMATION',?,?,?,?,?,?,?)",
                id,
                Long.parseLong(result.targetEmployeeId()),
                row.businessType(),
                row.businessId(),
                row.itemId(),
                json.writeValueAsString(detail),
                now());
        LOG.info("Executed proxy confirmation actor={} confirmationId={} businessType={} businessId={} itemId={}",
                current.id(), id, row.businessType(), row.businessId(), row.itemId());
        return finish(current, "executeProxyConfirmation", key, payload, id,
                ProxyViews.confirmation(json, row(id, false)));
    }

    private ProxyReceiptPort.ExecutionEvidence executionEvidence(ConfirmationRow row) {
        var metadata = json.readTree(row.evidenceMetadataJson());
        var signer = metadata.path("actualSignerEmployeeId");
        Object time = row.actualReceivedAt();
        Instant actual = time instanceof java.sql.Timestamp timestamp ? timestamp.toInstant()
                : ((java.time.LocalDateTime) time).toInstant(java.time.ZoneOffset.UTC);
        return new ProxyReceiptPort.ExecutionEvidence(actual, row.actualSigner(),
                signer.isNull() || signer.isMissingNode() ? null : signer.asLong(),
                metadata.path("delegatedReceipt").asBoolean(), row.approverAccountId(),
                row.evidenceMetadataJson(), row.evidenceSnapshotJson());
    }

    private ProxyReceiptPort business(String type) {
        var port = businesses.get(type);
        if (port == null) { throw invalid("PROXY_RECEIPT_BUSINESS_TYPE_INVALID"); }
        return port;
    }

    private void processor(Current current, String type, long request) {
        business(type).requireProcessor(current.id(), request);
    }

    private ConfirmationRow lockedCurrent(Actor actor, long id, boolean executing) {
        var hint = row(id, false);
        var snapshot =
                business(hint.businessType()).snapshot(
                        actor, hint.businessId(), hint.itemId(), executing);
        var row = row(id, true);
        // The stored snapshot is a raw JSON tree; keep the pre-JAVA-04 text round-trip comparison.
        same(snapshot, json.readTree(row.businessSnapshotJson()));
        requireDelegation(Boolean.TRUE.equals(row.delegatedReceipt()), row.evidenceKind(),
                row.delegationRelationship(), row.delegationBasis());
        return row;
    }

    private void requireDelegation(boolean delegated, String kind, String relationship, String basis) {
        if (delegated != "AUTHORIZED_PROXY".equals(kind)
                || delegated && (blank(relationship) || blank(basis))) {
            throw invalid("PROXY_RECEIPT_DELEGATION_REQUIRED");
        }
    }

    private void frozen(ConfirmationRow row) {
        same(
                evidence(row.id()),
                json.readTree(row.evidenceSnapshotJson()));
    }

    private List<Map<String, Object>> evidence(long id) {
        var rows = repository.lockEvidence(id);
        if (rows.isEmpty()) {
            throw conflict("PROXY_RECEIPT_SIGNED_ATTACHMENT_REQUIRED");
        }
        var store = storage.getIfAvailable();
        if (store == null) {
            throw conflict("PROXY_RECEIPT_EVIDENCE_UNAVAILABLE");
        }
        var result = new ArrayList<Map<String, Object>>();
        for (var row : rows) {
            if (!"CLEAN".equals(row.scanStatus())) {
                throw conflict("PROXY_RECEIPT_ATTACHMENT_NOT_CLEAN");
            }
            long size = row.sizeBytes();
            if (size <= 0 || size > 20L * 1024 * 1024) {
                throw conflict("PROXY_RECEIPT_ATTACHMENT_CHANGED");
            }
            try (var stream = store.open(UUID.fromString(row.objectId()))) {
                byte[] bytes = stream.readNBytes((int) size + 1);
                if (bytes.length != size || !hash(bytes).equals(row.contentSha256())) {
                    throw conflict("PROXY_RECEIPT_ATTACHMENT_CHANGED");
                }
            } catch (IOException error) {
                throw conflict("PROXY_RECEIPT_EVIDENCE_UNAVAILABLE");
            }
            var clean = new LinkedHashMap<String, Object>();
            clean.put("object_id", row.objectId());
            clean.put("content_sha256", row.contentSha256());
            clean.put("size_bytes", Long.toString(row.sizeBytes()));
            clean.put("original_filename", row.originalFilename());
            clean.put("business_version", Long.toString(row.businessVersion()));
            clean.put("uploader_account_id", Long.toString(row.uploaderAccountId()));
            clean.put("created_at", row.createdAt());
            clean.put("scan_status", row.scanStatus());
            result.add(clean);
        }
        return result;
    }

    private Current role(Actor actor, Role role) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(role)) {
            throw RequisitionFailure.forbidden();
        }
        return current;
    }

    private ConfirmationRow row(long id, boolean lock) {
        var row = repository.find(id, lock);
        if (row == null) {
            throw RequisitionFailure.unavailable();
        }
        return row;
    }

    private void reader(Current current, ConfirmationRow row) {
        if (current.has(Role.ASSET_ADMIN) && !"DRAFT".equals(row.confirmationStatus())
                || current.has(Role.WAREHOUSE_OPERATOR)
                        && row.creatorAccountId() == current.id()) {
            return;
        }
        if (current.has(Role.WAREHOUSE_OPERATOR)
                && business(row.businessType()).currentProcessor(
                        current.id(), row.businessId(), false)) {
            return;
        }
        throw RequisitionFailure.unavailable();
    }

    private void state(ConfirmationRow row, long version, String state) {
        if (row.version() != version || !state.equals(row.confirmationStatus())) {
            throw conflict("PROXY_RECEIPT_VERSION_CONFLICT");
        }
    }

    private void audit(
            Actor actor,
            Role role,
            String action,
            long id,
            long before,
            long after,
            Object detail) {
        db.update(
                "INSERT INTO fams_audit_event"
                    + " (request_id,actor_account_id,actor_role,action,resource_type,resource_id,"
                    + "before_version,after_version,occurred_at,detail_json)"
                    + " VALUES (?,?,?,?,'PROXY_CONFIRMATION',?,?,?,?,?)",
                actor.requestId().toString(),
                actor.id(),
                role.name(),
                action,
                id,
                before,
                after,
                now(),
                json.writeValueAsString(detail));
    }

    private <T> T replay(
            Current current, String operation, String key, Object payload, Class<T> type) {
        db.update("DELETE FROM fams_idempotency_record WHERE actor_account_id=?"
                + " AND operation_id=? AND idempotency_key=? AND expires_at<=CURRENT_TIMESTAMP(3)",
                current.id(), operation, key);
        var reply = repository.lockReply(current.id(), operation, key);
        if (reply == null) {
            return null;
        }
        if (!ProxyReceiptPayloads.matches(json, payload, reply.payloadSha256())) {
            throw conflict("PROXY_RECEIPT_IDEMPOTENCY_CONFLICT");
        }
        return json.readValue(reply.responseBodyJson(), type);
    }

    private <T extends ProxyViews.Reply> T finish(
            Current current,
            String operation,
            String key,
            Object payload,
            long id,
            T result) {
        db.update(
                "INSERT INTO fams_idempotency_record"
                    + " (actor_account_id,operation_id,idempotency_key,payload_sha256,result_status,http_status,"
                    + "response_body_json,resource_type,resource_id,resource_version,created_at,completed_at,"
                    + "expires_at)"
                    + " VALUES (?,?,?,?,'SUCCEEDED',200,?,'PROXY_CONFIRMATION',?,?,?,?,?)",
                current.id(),
                operation,
                key,
                digest(payload),
                json.writeValueAsString(result),
                id,
                result.version(),
                now(),
                now(),
                now().plus(24, ChronoUnit.HOURS));
        return result;
    }

    private void same(Object actual, Object expected) {
        var expectedNode =
                expected instanceof tools.jackson.databind.JsonNode node
                        ? node
                        : json.readTree(json.writeValueAsString(expected));
        if (!json.readTree(json.writeValueAsString(actual)).equals(expectedNode)) {
            throw conflict("PROXY_RECEIPT_SCOPE_CHANGED");
        }
    }

    private String digest(Object value) {
        return ProxyReceiptPayloads.digest(json, value);
    }

    private String hash(byte[] bytes) {
        return StoredFingerprint.hash(bytes);
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private RequisitionFailure conflict(String code) {
        return RequisitionFailure.conflict(code);
    }

    private RequisitionFailure invalid(String code) {
        return RequisitionFailure.invalid(code);
    }
}
