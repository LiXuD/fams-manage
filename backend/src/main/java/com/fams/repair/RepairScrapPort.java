package com.fams.repair;

import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.loan.LoanRepairPort;
import com.fams.repair.RepairFactoryService.ScrapEvidence;
import com.fams.repair.RepairService.FactoryLossScrap;
import com.fams.repair.RepairService.ScrapSource;

/** Repair-owned evidence, custody transfers and closure used by the scrap workflow. */
public interface RepairScrapPort {
    ScrapSource scrapSource(Actor actor, long id, long version, long assetVersion, long ownership, long lockVersion);

    ScrapSource factoryScrapSource(Actor actor, long id, long round, long replacement, long version,
            long roundVersion, long assetVersion, long ownership, long lockVersion);

    void handoffToScrap(Actor actor, Current current, ScrapSource source, long scrap,
            long lockVersion, long nextAssetVersion);

    boolean canRestoreFromScrap(long repair, long version, long asset, long assetVersion, long processor,
            LoanRepairPort.Context borrowing);

    void restoreFromScrap(Actor actor, Current current, long repair, long version, long asset, long scrap,
            long lockVersion, long nextAssetVersion, long processor, boolean factory);

    boolean matchesFactoryScrapEvidence(long repair, long asset, ScrapEvidence expected);

    void requireFactoryScrapEvidenceObjects(Current current, long repair, ScrapEvidence proof);

    FactoryLossScrap factoryLossScrap(long repair, long round, long asset, long processor);

    void closeFromFactoryLossScrap(Actor actor, Current current, FactoryLossScrap source, long assetVersion, long scrap);

    void closeFromScrap(Actor actor, Current current, long repair, long version, long asset, long assetVersion,
            long scrap, LoanRepairPort.Context borrowing);
}
