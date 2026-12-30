package com.fams.loss;

import com.fams.asset.AssetLossPort.RecoveryView;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.loss.LossReadRepository.Report;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;

/** Projects available actions from the already authorized report and its linked processors. */
record LossReportPolicy(Long factoryProcessor, Long returnProcessor, Long internalProcessor) {
    LossViews.ReportActions actions(Current actor, Report row, RecoveryView asset, JsonNode original,
            boolean photosAvailable, boolean applicant) {
        boolean warehouse = actor.has(Role.WAREHOUSE_OPERATOR);
        boolean owner = warehouse && Objects.equals(actor.id(), row.processorAccountId());
        boolean admin = actor.has(Role.ASSET_ADMIN);
        boolean creator = actor.id() == row.creatorAccountId();
        boolean pending = "PENDING_ADMIN_DECISION".equals(row.reportStatus());
        var search = searchActions(actor, row, warehouse, owner);
        var recovery = recoveryActions(row, asset, owner, applicant);
        return new LossViews.ReportActions(
                search.original(), recovery.request(), search.confirm(), recovery.followUp(),
                pending && admin, pending && (admin || creator), pending && creator && photosAvailable,
                search.claim(), "VERIFYING".equals(row.reportStatus()) && owner,
                search.factory(), recovery.factory(), search.internal(), recovery.internal(),
                canRequestScrap(actor, row, asset, original));
    }

    private record SearchActions(boolean original, boolean confirm, boolean claim, boolean factory,
        boolean internal) { }

    private SearchActions searchActions(Current actor, Report row, boolean warehouse, boolean owner) {
        boolean searching = "SEARCHING".equals(row.reportStatus());
        boolean confirm = searching && owner;
        boolean original = confirm && factoryProcessor == null && internalProcessor == null;
        boolean claim = "WAITING_WAREHOUSE_CLAIM".equals(row.reportStatus())
                && warehouse && matchesAllProcessors(actor.id());
        boolean linked = searching && warehouse;
        return new SearchActions(original, confirm, claim, linked && Objects.equals(factoryProcessor, actor.id()),
                linked && Objects.equals(internalProcessor, actor.id()));
    }

    private record RecoveryActions(boolean request, boolean followUp, boolean factory, boolean internal) { }

    private RecoveryActions recoveryActions(Report row, RecoveryView asset, boolean owner, boolean applicant) {
        if (!"CONFIRMED_LOST".equals(row.reportStatus()) || row.recoveredAt() != null || asset == null) {
            return new RecoveryActions(false, false, false, false);
        }
        boolean request = applicant && !asset.locked();
        boolean followUp = owner && !List.of("PENDING_SCRAP", "SCRAPPED").contains(asset.lifecycle());
        return new RecoveryActions(request && asset.eligible(), followUp,
                request && factoryProcessor != null && asset.factoryScrapEligible(),
                request && internalProcessor != null && "UNDER_REPAIR".equals(asset.lifecycle()));
    }

    private boolean matchesAllProcessors(long accountId) {
        return (factoryProcessor == null || factoryProcessor == accountId)
                && (returnProcessor == null || returnProcessor == accountId)
                && (internalProcessor == null || internalProcessor == accountId);
    }

    private static boolean canRequestScrap(Current actor, Report row, RecoveryView asset, JsonNode original) {
        return asset != null && asset.lifecycle().equals(original.path("lifecycle").asText())
                && "LOST".equals(asset.exceptionStatus())
                && (asset.eligible() || asset.factoryScrapEligible())
                && !asset.locked()
                && LossScrapSourcePort.canSubmit(actor, row)
                && LossScrapSourcePort.confirmedScrapSource(row, original);
    }
}
