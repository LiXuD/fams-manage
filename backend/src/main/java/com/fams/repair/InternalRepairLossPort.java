package com.fams.repair;

import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.repair.RepairService.LossSource;

/** Internal repair handoff and recovery within the loss report's transaction. */
public interface InternalRepairLossPort {
    LossSource lossSource(Actor actor, long id, long version, long assetVersion, long ownership, long lockVersion);

    void handoffToLoss(Actor actor, Current current, LossSource source, long report, long lockVersion);

    /** A null asset version restores the rejected initial report without an asset transition. */
    void resumeFromLoss(Actor actor, Current current, long repairId, long assetId, long processor,
            long report, long lossItem, Long assetVersion);
}
