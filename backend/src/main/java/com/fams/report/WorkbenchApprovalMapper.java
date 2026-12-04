package com.fams.report;

import java.time.LocalDateTime;
import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
interface WorkbenchApprovalMapper {
    List<Row> list(@Param("queue") String queue, @Param("businessType") String businessType,
            @Param("offset") int offset, @Param("limit") int limit);

    record Row(String businessType, String businessId, String parentId, String reference,
               String status, LocalDateTime changedAt) {}
}
