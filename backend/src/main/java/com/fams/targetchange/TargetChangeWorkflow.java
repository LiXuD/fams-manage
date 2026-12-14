package com.fams.targetchange;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.targetchange.TargetChangeRepository.Audit;
import com.fams.targetchange.TargetChangeRepository.ChangeQuery;
import com.fams.targetchange.TargetChangeRepository.ChangeRow;
import com.fams.targetchange.TargetChangeRepository.CompletedReceipt;
import com.fams.targetchange.TargetChangeRepository.NewChange;
import com.fams.targetchange.TargetChangeRepository.ReceiptKey;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Map;

/** A linked single-admin decision changes only the unfinished allocation's approved target. */
@Service
@Profile("fams-product")
@Transactional(isolation = Isolation.READ_COMMITTED)
public class TargetChangeWorkflow {
    private final TargetChangeRepository repository;
    private final ObjectMapper json;
    private final Clock clock;
    private final RequisitionActorContext actors;
    private final Map<String, TargetChangePort> domains;

    TargetChangeWorkflow(TargetChangeRepository repository, ObjectMapper json, Clock clock,
            RequisitionActorContext actors, java.util.List<TargetChangePort> domains) {
        this.repository = repository;
        this.json = json;
        this.clock = clock;
        this.actors = actors;
        this.domains = domains.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                TargetChangePort::businessType, value -> value));
    }

    public TargetChangeViews.Context context(Actor actor, String type, long business, long item) {
        return domain(type).context(actor, business, item);
    }

    public TargetChangeViews.Page list(Actor actor, String type, int page, int size) {
        return list(actor, type, page, size, null);
    }

    public TargetChangeViews.Page list(Actor actor, String type, int page, int size, Long businessId) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN) && !current.has(Role.WAREHOUSE_OPERATOR)) { throw TargetChangeFailure.forbidden(); }
        domain(type);
        var result = repository.list(
                new ChangeQuery(type, current.has(Role.ASSET_ADMIN) ? null : current.id(), businessId, page, size));
        return new TargetChangeViews.Page(
                result.rows().stream().map(this::clean).toList(), result.total(), page, size,
                current.has(Role.ASSET_ADMIN), current.has(Role.WAREHOUSE_OPERATOR));
    }

    public TargetChangeViews.Change propose(Actor actor, String type, long version, String key, TargetChangeInput.Proposal input) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.WAREHOUSE_OPERATOR)) { throw TargetChangeFailure.forbidden(); }
        var business = domain(type);
        business.requireProcessor(current.id(), input.businessId());
        // Pure target decoding precedes fingerprinting; current references are checked only after replay.
        var canonical = input.withTarget(business.canonicalTarget(input.target()));
        String operation = "REQUISITION".equals(type) ? "propose" : "propose:" + type;
        var replay = replay(current, operation, key, version, canonical, TargetChangeViews.Change.class);
        if (replay != null) { return replay; }
        var snapshot = business.context(actor, canonical.businessId(), canonical.itemId());
        // The proposal snapshot arrives as a raw HTTP Map; keep the pre-JAVA-04 text round-trip.
        if (snapshot.version() != version || !same(snapshot, canonical.snapshot())) {
            throw TargetChangeFailure.conflict("TARGET_CHANGE_SCOPE_CHANGED");
        }
        business.validateTarget(canonical.businessId(), canonical.itemId(), canonical.target());
        if (same(snapshot.target(), canonical.target())) { throw TargetChangeFailure.invalid("TARGET_CHANGE_UNCHANGED"); }
        if (!snapshot.assetCode().equals(canonical.observedAssetCode())) { throw TargetChangeFailure.conflict("HANDOVER_ASSET_CODE_MISMATCH"); }
        if (repository.hasPendingChange(type, canonical.businessId(), canonical.itemId())) {
            throw TargetChangeFailure.conflict("TARGET_CHANGE_ALREADY_PENDING");
        }
        long id = repository.insert(new NewChange(
                type, canonical.businessId(), canonical.itemId(), json.writeValueAsString(snapshot),
                json.writeValueAsString(canonical.target()), canonical.reason(), canonical.observedAssetCode(),
                canonical.physicalVerification(), current.id(), now()));
        repository.openTodo(id, now());
        audit(actor, current, id, "TARGET_CHANGE_PROPOSED", 0, 0);
        return finish(current, operation, key, version, canonical, clean(requireChange(id, false)));
    }

    public TargetChangeViews.Change decide(Actor actor, String type, long id, long version, String key, TargetChangeInput.Decision input) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) { throw TargetChangeFailure.forbidden(); }
        var initial = requireChange(id, false);
        if (!type.equals(initial.businessType())) { throw TargetChangeFailure.unavailable(); }
        var replay = replay(current, "decide:" + id, key, version, input, TargetChangeViews.Change.class);
        if (replay != null) { return replay; }
        long request = initial.businessId(), item = initial.itemId();
        var business = domain(type);
        business.lockHeader(request);
        var proposal = requireChange(id, true);
        if (proposal.version() != version || !"PENDING".equals(proposal.status())) {
            throw TargetChangeFailure.conflict("TARGET_CHANGE_VERSION_CONFLICT");
        }
        if ("APPROVED".equals(input.result())) {
            var snapshot = business.context(actor, request, item);
            // The stored source snapshot is a raw JSON tree; keep the text round-trip comparison.
            if (!same(snapshot, json.readTree(proposal.sourceSnapshotJson()))) {
                throw TargetChangeFailure.conflict("TARGET_CHANGE_SCOPE_CHANGED");
            }
            business.apply(actor, request, item, json.readTree(proposal.proposedTargetJson()),
                    proposal.observedAssetCode(), id);
        }
        repository.decide(id, current.id(), input.result(), input.reason(), now());
        repository.closeTodo(id, now());
        audit(actor, current, id, "TARGET_CHANGE_" + input.result(), version, version + 1);
        return finish(current, "decide:" + id, key, version, input, clean(requireChange(id, false)));
    }

    private TargetChangePort domain(String type) {
        var result = domains.get(type);
        if (result == null) { throw TargetChangeFailure.invalid("TARGET_CHANGE_BUSINESS_INVALID"); }
        return result;
    }

    private <T> T replay(Current current, String operation, String key, long version, Object input, Class<T> type) {
        var receipt = repository.lockReceipt(new ReceiptKey(current.id(), "targetChange:" + operation, key));
        if (receipt == null) {
            return null;
        }
        if (!repository.receiptExpiry(receipt.id()).isAfter(clock.instant())) {
            repository.deleteReceipt(receipt.id());
            return null;
        }
        if (!fingerprint(version, input).equals(receipt.payloadSha256())) {
            throw TargetChangeFailure.conflict("TARGET_CHANGE_IDEMPOTENCY_CONFLICT");
        }
        return json.readValue(receipt.responseBodyJson(), type);
    }

    private <T extends TargetChangeViews.Reply> T finish(Current current, String operation, String key, long version, Object input, T result) {
        repository.saveReceipt(new CompletedReceipt(
                new ReceiptKey(current.id(), "targetChange:" + operation, key), fingerprint(version, input),
                json.writeValueAsString(result), Long.parseLong(result.id()), result.version(),
                now(), now(), Timestamp.from(clock.instant().plusSeconds(86400))));
        return result;
    }

    private String fingerprint(long version, Object input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(Map.of("version", version, "input", input)).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    private boolean same(Object left, Object right) { return json.readTree(json.writeValueAsString(left)).equals(json.readTree(json.writeValueAsString(right))); }
    private Timestamp now() { return Timestamp.from(clock.instant()); }
    private ChangeRow requireChange(long id, boolean lock) {
        var row = repository.find(id, lock);
        if (row == null) {
            throw TargetChangeFailure.unavailable();
        }
        return row;
    }

    private TargetChangeViews.Change clean(ChangeRow row) {
        var proposedTarget = json.readTree(row.proposedTargetJson());
        var display = domain(row.businessType()).targetDisplay(proposedTarget);
        return TargetChangeViews.change(json, row, proposedTarget, display);
    }

    private void audit(Actor actor, Current current, long id, String action, long before, long after) {
        repository.audit(new Audit(actor.requestId().toString(), current.id(),
                "TARGET_CHANGE_PROPOSED".equals(action) ? "WAREHOUSE_OPERATOR" : "ASSET_ADMIN",
                action, id, before, after, now()));
    }
}
