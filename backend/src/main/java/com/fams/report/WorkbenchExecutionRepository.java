package com.fams.report;

import java.util.List;
import java.util.Optional;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("fams-product")
class WorkbenchExecutionRepository {
    private final WorkbenchExecutionMapper mapper;

    WorkbenchExecutionRepository(WorkbenchExecutionMapper mapper) {
        this.mapper = mapper;
    }

    List<WorkbenchExecutionRow> list(long accountId, String queue, String businessType, int offset, int limit) {
        return mapper.list(accountId, queue, businessType, offset, limit);
    }

    Optional<WorkbenchScrapCorrectionRow> scrapCorrection(long correctionId) {
        return Optional.ofNullable(mapper.scrapCorrection(correctionId));
    }

    Optional<WorkbenchProxyExecutionRow> proxyExecution(long confirmationId) {
        return Optional.ofNullable(mapper.proxyExecution(confirmationId));
    }

    boolean requestAssistance(WorkbenchExecutionAssistance command) {
        return mapper.openAssistance(command) > 0 || mapper.hasActiveAssistance(command);
    }

    boolean requestAssetAssistance(AssetExecutionAssistance command) {
        return mapper.openAssetAssistance(command) > 0 || mapper.hasActiveAssetAssistance(command);
    }

    boolean resolveAssistance(long todoId) {
        return mapper.resolveAssistance(todoId) > 0 || mapper.isResolvedAssistance(todoId);
    }
}
