package com.fams.repair;

import java.time.LocalDateTime;

/** Fixed repair persistence projections. Snapshot values keep their stored JSON shape. */
final class RepairReadRows {
    private RepairReadRows() {}

    record Header(
            Long id, Long assetId, Long creatorAccountId, long version, long assetVersion, String repairStatus,
            String fault, String impact, LocalDateTime occurredAt, String allowedMethod, Long processorAccountId,
            long ownershipVersion, LocalDateTime claimedAt, LocalDateTime acceptedAt, LocalDateTime completedAt,
            String sourceSnapshotJson, Long responsibleEmployeeId, Long sharedResponsibleEmployeeId,
            Long usingOrganizationId, String approvalSnapshotJson, String loanSnapshotJson, String timezoneId,
            LocalDateTime createdAt) {}

    record Decision(
            Long id, Long repairId, long beforeVersion, long afterVersion, String result, String allowedMethod,
            String snapshotJson, String reason, Long actorAccountId, LocalDateTime recordedAt) {}

    record Event(
            Long id, Long repairId, String action, long beforeVersion, long afterVersion, Long actorAccountId,
            String actorUsername, String actorRole, String detailJson, LocalDateTime occurredAt) {}

    record PhysicalHandling(
            Long repairId, Long handlerEmployeeId, Long actualLocationId, long locationVersion,
            long beforeAssetVersion, LocalDateTime occurredAt, String evidence, Long actorAccountId,
            LocalDateTime recordedAt) {}

    record Inbound(
            Long repairId, Long warehouseId, Long locationId, long warehouseVersion, long locationVersion,
            long beforeAssetVersion, LocalDateTime occurredAt, String evidence, Long actorAccountId,
            LocalDateTime recordedAt) {}

    record Handover(
            Long id, Long repairId, long roundNumber, String handoverStatus, Long activeRepairId,
            String targetSnapshotJson, long beforeAssetVersion, LocalDateTime deliveredAt, String deliveryEvidence,
            long deliveredBy, LocalDateTime recordedAt, LocalDateTime receiptAt, String receiptEvidence,
            Long receivedBy) {}

    record Target(
            Long id, Long repairId, Long proposalId, String targetJson, Long receiverAccountId, Long employeeId,
            Long organizationId, String custodyType, long approvedBy, LocalDateTime approvedAt) {}

    record Recollection(
            Long handoverId, Long handlerEmployeeId, Long actualLocationId, long locationVersion,
            LocalDateTime occurredAt, String evidence, Long actorAccountId, LocalDateTime recordedAt) {}

    record Receipt(long repairId, String payloadSha256, String responseJson) {}

    record ConflictEvent(String actorUsername, LocalDateTime occurredAt) {}

    record OperatorCandidate(long id, String name) {}

    record ProcessorAccount(Long employeeId, String status, boolean initialPasswordRequired) {}

    record ReturnOrigin(long followupId, String sourceContextJson) {}
}
