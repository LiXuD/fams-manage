package com.fams.repair;

import java.util.List;
import java.util.stream.Collectors;

/** Projections for a record-authorized reader without the independent repair cost grant. */
final class RepairFactoryRedaction {
    private RepairFactoryRedaction() {}

    static boolean financial(String purpose) {
        return "QUOTE".equals(purpose) || "COST_RECEIPT".equals(purpose);
    }

    static RepairViews.FactoryScopeView scope(RepairViews.FactoryScopeView s) {
        if (s == null) {
            return null;
        }
        return new RepairViews.FactoryScopeView(s.id(), s.repairId(), s.scopeStatus(), s.allowedMethod(),
                null, null, null, s.requestedBy(), s.requestedAt(), null, s.decidedBy(), s.decidedAt(),
                s.version(), null, null);
    }

    static RepairViews.FactoryEventRow event(RepairViews.FactoryEventRow e) {
        return new RepairViews.FactoryEventRow(e.id(), e.repairId(), e.scopeId(), e.roundId(), e.action(),
                e.beforeVersion(), e.afterVersion(), e.actorAccountId(), e.actorUsername(), e.actorRole(),
                null, e.recordedAt());
    }

    static RepairViews.FactoryRoundView round(RepairViews.FactoryRoundView r) {
        if (r == null) {
            return null;
        }
        var evidence = r.evidence() == null ? null : r.evidence().stream()
                .filter(item -> !financial(item.purpose())).toList();
        var visibleIds = evidence == null ? java.util.Set.<String>of() : evidence.stream()
                .map(RepairViews.FactoryEvidenceRow::objectId).collect(Collectors.toSet());
        var files = r.files() == null ? null : r.files().stream()
                .filter(file -> visibleIds.contains(file.objectId())).toList();
        return new RepairViews.FactoryRoundView(r.id(), r.repairId(), r.assetId(), r.scopeId(),
                r.dispatchScopeId(), r.roundNumber(), r.roundStatus(), r.providerName(), r.serviceContact(),
                r.servicePhone(), r.expectedReturnDate(), r.fault(), r.createdBy(), r.createdAt(),
                r.dispatchedAt(), r.dispatchedBy(), r.dispatchEvidence(), r.receivedAt(), r.receivedBy(),
                r.receiveLocationId(), r.receiveLocationVersion(), r.conditionResult(), r.treatmentResult(),
                null, r.cancelReason(), r.version(), List.of(), null, r.originalIdentity(),
                r.actions() == null ? null : new RepairViews.FactoryRoundActions(false, false, false),
                evidence, files);
    }

    static RepairViews.FactoryReply reply(RepairViews.FactoryReply r) {
        return new RepairViews.FactoryReply(r.repairId(), r.version(), r.assetVersion(), r.ownershipVersion(),
                r.status(), r.processorAccountId(), r.lockVersion(), scope(r.scope()), round(r.round()),
                r.partsChangeId(), r.replacementId(), r.sourceId(), r.replacementAssetId(),
                r.inboundReceiptId(), r.objectId());
    }
}
