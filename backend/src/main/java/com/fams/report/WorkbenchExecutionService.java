package com.fams.report;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("fams-product")
class WorkbenchExecutionService {
    private final WorkbenchExecutionRepository repository;
    private final RequisitionActorContext actors;

    WorkbenchExecutionService(WorkbenchExecutionRepository repository, RequisitionActorContext actors) {
        this.repository = repository;
        this.actors = actors;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Page list(RequisitionActorContext.Actor actor, Queue queue, BusinessType businessType,
            int page, int pageSize) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.WAREHOUSE_OPERATOR)) {
            throw new WorkbenchTodoService.Forbidden();
        }
        var records = repository.list(current.id(), queue.name(), businessType == null ? null : businessType.name(),
                (page - 1) * pageSize, pageSize + 1);
        var items = records.stream().limit(pageSize)
                .map(row -> new Execution(row.businessType(), row.businessId(), row.parentId(), row.reference(),
                        row.status(), row.stage(), row.action(), row.processorAccountId(), row.processorName(),
                        row.changedAt().toInstant(ZoneOffset.UTC))).toList();
        return new Page(page, records.size() > pageSize, items);
    }

    enum Queue { UNCLAIMED, MINE, ALL }

    enum BusinessType {
        INBOUND, REQUISITION, TRANSFER, ASSET_RETURN, REPAIR, LOST_REPORT, LOSS_RECOVERY, SCRAP,
        SCRAP_CORRECTION, SCRAP_REVERSAL, SCRAP_RECOVERY, PROXY_CONFIRMATION
    }

    record Execution(String businessType, String businessId, String parentId, String reference,
                     String status, String stage, String action, String processorAccountId, String processorName,
                     Instant changedAt) {}

    record Page(int page, boolean more, List<Execution> items) {}
}
