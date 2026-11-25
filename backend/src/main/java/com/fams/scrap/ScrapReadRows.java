package com.fams.scrap;

/** Stable columns read from scrap storage. JSON snapshots retain their stored shape. */
final class ScrapReadRows {
    private ScrapReadRows() {}

    record RequestRow(long id, long assetId, long creatorAccountId, Long processorAccountId, String sourceType,
            Long sourceBusinessId, String sourceSnapshotJson, String reason, String observedCondition,
            String proposedDisposition, String requestStatus, String decisionSnapshotJson, String executionSnapshotJson,
            long assetVersion, long ownershipVersion, long version, String initialBatchId, Long initialSheetRow) {}

    record DispositionRow(String dispositionStatus, String dueDate, long version, String custodySnapshotJson,
            String completionSnapshotJson, long processorAccountId) {}

    record CorrectionRow(long id, String correctionStatus, Long processorAccountId, long assetVersion,
            Long lockVersion, long targetLocationId, long targetLocationVersion, long ownershipVersion, long version,
            String reason, String targetLocationName) {}

    record ReversalRow(long id, String reversalStatus, Long processorAccountId, long assetVersion,
            long targetLocationId, long targetLocationVersion, long ownershipVersion, long version,
            String reason, String targetLocationName) {}

    record RecoveryRow(long id, String recoveryStatus, Long processorAccountId, long assetVersion,
            String reason, String foundAt, long temporaryLocationId, long temporaryLocationVersion,
            String temporaryLocationName, long temporaryCustodianEmployeeId, String temporaryCustodianName,
            long targetLocationId, long targetLocationVersion, String targetLocationName, long ownershipVersion,
            long version) {}

    record Details(Long lockVersion, DispositionRow disposition, CorrectionRow correction,
            ReversalRow reversal, RecoveryRow recovery) {}

    record ChoiceRow(long id, String name, long version) {}
}
