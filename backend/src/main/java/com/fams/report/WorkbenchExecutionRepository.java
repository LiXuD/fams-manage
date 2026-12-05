package com.fams.report;

import java.util.List;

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
}
