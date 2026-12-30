package com.fams.repair;

import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.repair.RepairReadRows.Handover;
import com.fams.repair.RepairReadRows.Header;

import java.util.Objects;

/** Action projection only. Write operations independently revalidate the current role, owner and lock. */
record RepairDetailPolicy(Current actor, Header row, Long lockVersion, Handover outstanding) {
    record Handling(boolean inheritedReturn, boolean away, boolean noCost) { }

    record ReturnAccess(boolean receiver, boolean returnable) { }

    RepairViews.ReportActions actions(Handling handling, ReturnAccess returns,
            boolean photosAvailable, RepairViews.FactorySummary factory) {
        boolean admin = actor.has(Role.ASSET_ADMIN);
        boolean warehouse = actor.has(Role.WAREHOUSE_OPERATOR);
        boolean owner = warehouse && Objects.equals(actor.id(), row.processorAccountId());
        var pending = pendingActions(admin, warehouse, photosAvailable);
        boolean processing = "WAREHOUSE_PROCESSING".equals(row.repairStatus());
        // A factory follow-up freezes physical handling but does not remove reassignment rights.
        boolean available = factory == null || !factory.followupOpen();
        boolean canHandle = available && processing && owner && lockVersion != null;
        var physical = handlingActions(handling, canHandle);
        var delivery = returnActions(handling, returns, canHandle, available && processing);
        boolean reassign = admin && processing && lockVersion != null && row.processorAccountId() != null;
        Boolean manageFactory = admin || owner ? Boolean.TRUE : null;
        return new RepairViews.ReportActions(
                pending.approve(), pending.claim(),
                physical.acceptInPlace(), physical.completeInPlace(), physical.acceptAway(), physical.closeInbound(),
                pending.addPhoto(), pending.cancel(),
                physical.report(), delivery.deliver(), delivery.deliver(), delivery.receive(), delivery.receive(),
                delivery.recollect(), reassign, delivery.proxy(), manageFactory, physical.report());
    }

    private record HandlingActions(boolean acceptInPlace, boolean completeInPlace, boolean acceptAway,
            boolean closeInbound, boolean report) { }

    private HandlingActions handlingActions(Handling handling, boolean canHandle) {
        boolean accepted = row.acceptedAt() != null;
        boolean acceptAway = canHandle && !handling.away();
        boolean inPlace = acceptAway && !handling.inheritedReturn();
        boolean close = canHandle && accepted && outstanding == null;
        return new HandlingActions(inPlace && !accepted, inPlace && accepted, acceptAway, close,
                close && handling.noCost());
    }

    private record ReturnActions(boolean deliver, boolean receive, boolean recollect, boolean proxy) { }

    private ReturnActions returnActions(Handling handling, ReturnAccess returns, boolean canHandle,
        boolean available) {
        boolean deliver = canHandle && handling.away() && outstanding == null && returns.returnable();
        boolean waiting = outstanding != null && "WAITING_RECEIPT".equals(outstanding.handoverStatus());
        boolean receive = available && returns.receiver() && waiting;
        return new ReturnActions(deliver, receive, canHandle && outstanding != null, canHandle && waiting);
    }

    private record PendingActions(boolean approve, boolean claim, boolean addPhoto, boolean cancel) { }

    private PendingActions pendingActions(boolean admin, boolean warehouse, boolean photosAvailable) {
        boolean pending = "PENDING_ADMIN_DECISION".equals(row.repairStatus());
        boolean creator = actor.id() == row.creatorAccountId();
        return new PendingActions(admin && pending, warehouse && "WAITING_WAREHOUSE_CLAIM".equals(row.repairStatus()),
                photosAvailable && pending && creator, pending && (admin || creator));
    }
}
