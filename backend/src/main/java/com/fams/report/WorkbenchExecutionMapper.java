package com.fams.report;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
interface WorkbenchExecutionMapper {
    List<WorkbenchExecutionRow> list(@Param("accountId") long accountId, @Param("queue") String queue,
            @Param("businessType") String businessType, @Param("offset") int offset, @Param("limit") int limit);
}
