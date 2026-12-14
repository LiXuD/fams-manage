package com.fams.report;

import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("fams-product")
class WorkbenchApprovalRepository {
    private final WorkbenchApprovalMapper mapper;

    WorkbenchApprovalRepository(WorkbenchApprovalMapper mapper) {
        this.mapper = mapper;
    }

    List<WorkbenchApprovalRow> list(String queue, String businessType, int offset, int limit) {
        return mapper.list(queue, businessType, offset, limit);
    }
}
