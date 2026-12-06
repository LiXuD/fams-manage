package com.fams.asset;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
interface AssetRelatedRecordsMapper {
    record Scope(long assetId, AssetRelatedRecords.Section section, boolean administrator,
                 long accountId, long employeeId, long organizationId, boolean departmentManager, boolean employeeRole) {}

    record Row(String kind, long id, String status, LocalDateTime occurredAt) {}

    List<Row> list(@Param("scope") Scope scope, @Param("limit") int limit, @Param("offset") long offset);

    long count(@Param("scope") Scope scope);
}
