package com.fams.scrap;

import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.scrap.ScrapReadRows.Details;
import com.fams.scrap.ScrapReadRows.RequestRow;

import java.util.Objects;

/** Scrap action flags are derived from the original rows, independently of wire formatting. */
record ScrapActionPolicy(Current actor, RequestRow row, Details details) {
    private record Followup(boolean decide, boolean claim, boolean execute) {
        private static final Followup NONE = new Followup(false, false, false);
    }

    private Followup followup(String status, Long processor) {
        return new Followup(
                actor.has(Role.ASSET_ADMIN) && "PENDING_ADMIN_DECISION".equals(status),
                actor.has(Role.WAREHOUSE_OPERATOR) && "WAITING_WAREHOUSE_CLAIM".equals(status),
                owns(processor) && "PROCESSING".equals(status));
    }

    private boolean owns(Long processor) {
        return actor.has(Role.WAREHOUSE_OPERATOR) && Objects.equals(actor.id(), processor);
    }

    ScrapViews.Actions actions() {
        if (ScrapReadService.auditOnly(actor)) {
            return ScrapViews.denied();
        }
        var correction = details.correction();
        var reversal = details.reversal();
        var recovery = details.recovery();
        var correct = correction == null ? Followup.NONE
                : followup(correction.correctionStatus(), correction.processorAccountId());
        var reverse = reversal == null ? Followup.NONE
                : followup(reversal.reversalStatus(), reversal.processorAccountId());
        var recover = recovery == null ? Followup.NONE
                : followup(recovery.recoveryStatus(), recovery.processorAccountId());

        var disposition = dispositionActions(reversal == null, recovery == null);
        boolean processing = owns(row.processorAccountId()) && "PROCESSING".equals(row.requestStatus());
        return new ScrapViews.Actions(
                actor.has(Role.ASSET_ADMIN) && "PENDING_ADMIN_DECISION".equals(row.requestStatus()),
                details.lockVersion() != null && ScrapReviewService.mayCancel(actor, row.sourceType(),
                        row.requestStatus(), row.creatorAccountId()),
                actor.has(Role.WAREHOUSE_OPERATOR) && "WAITING_WAREHOUSE_CLAIM".equals(row.requestStatus()),
                processing && ScrapReviewService.physicalSource(row.sourceType()),
                processing && "LOSS".equals(row.sourceType()),
                processing && "FACTORY_REPLACEMENT".equals(row.sourceType()),
                disposition.dispose(),
                mayCorrect(correction == null),
                correct.decide(), correct.claim(), correct.execute(),
                disposition.reverse(),
                reverse.decide(), reverse.claim(), reverse.execute(),
                disposition.recover(),
                recover.decide(), recover.claim(), recover.execute());
    }

    private boolean mayCorrect(boolean noCorrection) {
        return actor.has(Role.ASSET_ADMIN) && "RESTORE_REQUIRED".equals(row.requestStatus())
                && "STANDALONE".equals(row.sourceType()) && noCorrection;
    }

    private record DispositionActions(boolean dispose, boolean reverse, boolean recover) { }

    private DispositionActions dispositionActions(boolean noReversal, boolean noRecovery) {
        var disposition = details.disposition();
        if (disposition == null) {
            return new DispositionActions(false, false, false);
        }
        boolean pending = "PENDING_DISPOSITION".equals(disposition.dispositionStatus());
        boolean writtenOff = "LOSS_WRITTEN_OFF".equals(disposition.dispositionStatus());
        boolean dispose = pending && ScrapReviewService.physicalSource(row.sourceType())
                && "EXECUTED".equals(row.requestStatus()) && owns(disposition.processorAccountId());
        return new DispositionActions(dispose,
                noReversal && pending && ScrapReadService.mayRequestReversal(actor, row),
                noRecovery && writtenOff && ScrapReadService.mayRequestRecovery(actor, row));
    }
}
