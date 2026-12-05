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
class WorkbenchApprovalService {
    private final WorkbenchApprovalRepository repository;
    private final RequisitionActorContext actors;

    WorkbenchApprovalService(WorkbenchApprovalRepository repository, RequisitionActorContext actors) {
        this.repository = repository;
        this.actors = actors;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Page list(RequisitionActorContext.Actor actor, Queue queue, BusinessType businessType,
            int page, int pageSize) {
        if (!actors.revalidateLocked(actor).has(Role.ASSET_ADMIN)) {
            throw new WorkbenchTodoService.Forbidden();
        }
        var records = repository.list(queue.name(), businessType == null ? null : businessType.name(),
                (page - 1) * pageSize, pageSize + 1);
        var rows = records.stream().limit(pageSize)
                .map(row -> new Approval(row.businessType(), row.businessId(), row.parentId(),
                        row.reference(), row.status(), row.changedAt().toInstant(ZoneOffset.UTC))).toList();
        return new Page(page, records.size() > pageSize, rows);
    }

    enum Queue { PENDING, PROCESSING, HISTORY }

    enum BusinessType {
        INBOUND, REQUISITION, TRANSFER, LOAN_EXTENSION, REQUISITION_EXTENSION, ASSET_RETURN,
        REPAIR, REPAIR_FACTORY_SCOPE, LOST_REPORT, LOSS_RECOVERY, SCRAP, SCRAP_CORRECTION, SCRAP_REVERSAL,
        SCRAP_RECOVERY, PROXY_CONFIRMATION, REQUISITION_TARGET_CHANGE, TRANSFER_TARGET_CHANGE, REPAIR_TARGET_CHANGE
    }

    record Approval(String businessType, String businessId, String parentId, String reference,
                    String status, Instant changedAt) {}

    record Page(int page, boolean more, List<Approval> items) {}
}
