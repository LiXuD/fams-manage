package com.fams.report;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
interface WorkbenchExecutionMapper {
    List<WorkbenchExecutionRow> list(@Param("accountId") long accountId, @Param("queue") String queue,
            @Param("businessType") String businessType, @Param("offset") int offset, @Param("limit") int limit);

    WorkbenchScrapCorrectionRow scrapCorrection(long correctionId);

    WorkbenchProxyExecutionRow proxyExecution(long confirmationId);

    int openAssistance(WorkbenchExecutionAssistance command);

    boolean hasActiveAssistance(WorkbenchExecutionAssistance command);

    int openAssetAssistance(AssetExecutionAssistance command);

    boolean hasActiveAssetAssistance(AssetExecutionAssistance command);

    int resolveAssistance(long todoId);

    boolean isResolvedAssistance(long todoId);
}
