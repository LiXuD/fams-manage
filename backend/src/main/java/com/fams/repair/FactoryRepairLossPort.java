package com.fams.repair;

import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.repair.RepairFactoryService.LossSource;

/** Loss operations on a dispatched factory round. The caller retains the transaction and receipt. */
public interface FactoryRepairLossPort {
    LossSource lossSource(Actor actor, long repairId, long roundId, long repairVersion,
            long roundVersion, long assetVersion, long ownershipVersion, long lockVersion);

    void handoffToLoss(Actor actor, LossSource source, long reportId, long lockVersion);

    void restoreFromLoss(Actor actor, long repairId, long roundId, long assetId, long reportId);

    void resumeAfterLoss(Actor actor, long repairId, long roundId, long assetId,
            long reportId, long lossItemId, long assetVersion);
}
