package com.fams.inbound;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Inventory may link a submitted receipt; it never gains the warehouse creator's draft rights. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class InventoryInboundPort {
    private static final Logger LOG = LoggerFactory.getLogger(InventoryInboundPort.class);
    /**
     * Locked read model of one submitted receipt line for the inventory flow: receipt identity,
     * version and status together with the referenced asset's identity, version, card stage, line
     * execution status and whether an acceptance row already exists for it.
     */
    public record Context(
            String receiptId,
            long version,
            String status,
            String assetId,
            String assetCode,
            long assetVersion,
            String cardStage,
            String itemStatus,
            boolean accepted) {}

    private final InboundTransitionRepository repository;
    private final RequisitionActorContext actors;

    /**
     * Wires the port to the inbound tables and the actor revalidation used to enforce the
     * inventory-administrator role.
     *
     * @param repository reads receipts, items, assets and acceptances under row locks
     * @param actors context revalidating the caller and checking the asset-admin role
     */
    public InventoryInboundPort(InboundTransitionRepository repository, RequisitionActorContext actors) {
        this.repository = repository;
        this.actors = actors;
    }

    /**
     * Resolves a submitted receipt line by receipt number and asset code (shared lock) and returns
     * its full context. Only submitted receipts match, so creator-private drafts stay invisible to
     * the inventory flow.
     *
     * @param actor inventory actor, must hold the asset-admin role
     * @param receiptNumber receipt number to look up
     * @param assetCode asset code identifying the line within the receipt
     * @return the locked context of the matching line, or null when no submitted receipt contains
     *         that asset code
     * @throws IllegalArgumentException when the actor does not hold the asset-admin role
     */
    public Context find(
            RequisitionActorContext.Actor actor, String receiptNumber, String assetCode) {
        LOG.debug("Inbound receipt lookup by number {} asset code {}.", receiptNumber, assetCode);
        if (!actors.revalidateLocked(actor).has(Role.ASSET_ADMIN)) {
            throw new IllegalArgumentException("Inventory administrator required");
        }
        var match = repository.findSubmittedItem(receiptNumber, assetCode);
        return match == null ? null : context(actor, match.receiptId(), match.assetId());
    }

    /**
     * Loads the locked context of one submitted receipt line by id. Both the receipt and the line
     * are read {@code FOR UPDATE} so the inventory caller can safely link against them; submitted
     * receipts with exactly one matching line only produce a context.
     *
     * @param actor inventory actor, must hold the asset-admin role
     * @param receiptId inbound receipt id
     * @param assetId asset id of the line within that receipt
     * @return the locked context, or null when the receipt is unsubmitted/unknown or the line does
     *         not match exactly once
     * @throws IllegalArgumentException when the actor does not hold the asset-admin role
     */
    public Context context(RequisitionActorContext.Actor actor, long receiptId, long assetId) {
        if (!actors.revalidateLocked(actor).has(Role.ASSET_ADMIN)) {
            throw new IllegalArgumentException("Inventory administrator required");
        }
        var receipt = repository.lockSubmittedReceipt(receiptId);
        if (receipt == null) {
            return null;
        }
        var lines = repository.lockSubmittedAssetLines(receiptId, assetId);
        if (lines.size() != 1) {
            return null;
        }
        var line = lines.getFirst();
        return new Context(Long.toString(receiptId), receipt.version(), receipt.receiptStatus(),
                Long.toString(assetId), line.assetCode(), line.assetVersion(), line.cardStage(),
                line.executionStatus(), line.accepted());
    }
}
