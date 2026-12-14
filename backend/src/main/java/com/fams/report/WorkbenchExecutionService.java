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

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public ScrapCorrection scrapCorrection(RequisitionActorContext.Actor actor, long correctionId) {
        if (!actors.revalidateLocked(actor).has(Role.WAREHOUSE_OPERATOR)) {
            throw new WorkbenchTodoService.Forbidden();
        }
        var row = repository.scrapCorrection(correctionId).orElseThrow(CorrectionUnavailable::new);
        return new ScrapCorrection(row.correctionId(), row.scrapRequestId(), row.assetCode(), row.assetName(),
                row.targetCode(), row.targetName(), row.status(), row.processorName(),
                row.changedAt().toInstant(ZoneOffset.UTC));
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public ProxyExecution proxyExecution(RequisitionActorContext.Actor actor, long confirmationId) {
        if (!actors.revalidateLocked(actor).has(Role.WAREHOUSE_OPERATOR)) {
            throw new WorkbenchTodoService.Forbidden();
        }
        var row = repository.proxyExecution(confirmationId).orElseThrow(ProxyExecutionUnavailable::new);
        return new ProxyExecution(row.confirmationId(), row.businessType(), row.businessId(), row.itemId(),
                row.assetCode(), row.status(), row.processorName(), row.recordedReceiptAt().toInstant(ZoneOffset.UTC),
                row.executedAt() == null ? null : row.executedAt().toInstant(ZoneOffset.UTC));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requestAssistance(RequisitionActorContext.Actor actor, BusinessType type, long businessId,
            long processorAccountId) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.WAREHOUSE_OPERATOR)) {
            throw new WorkbenchTodoService.Forbidden();
        }
        if (!repository.requestAssistance(new WorkbenchExecutionAssistance(
                type.name(), businessId, current.id(), processorAccountId))) {
            throw new AssistanceUnavailable();
        }
    }

    static final class AssistanceUnavailable extends RuntimeException {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requestAssetAssistance(RequisitionActorContext.Actor actor, String assetCode) {
        var current = actors.revalidateLocked(actor);
        boolean managesDepartment = current.has(Role.DEPARTMENT_ASSET_MANAGER);
        if ((!current.has(Role.EMPLOYEE) && !managesDepartment)
                || !repository.requestAssetAssistance(new AssetExecutionAssistance(
                        assetCode, current.employeeId(), current.organizationId(), managesDepartment))) {
            throw new AssetAssistanceUnavailable();
        }
    }

    static final class AssetAssistanceUnavailable extends RuntimeException {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void resolveAssistance(RequisitionActorContext.Actor actor, long todoId) {
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) {
            throw new WorkbenchTodoService.Forbidden();
        }
        if (!repository.resolveAssistance(todoId)) {
            throw new AssetAssistanceUnavailable();
        }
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

    record ScrapCorrection(String correctionId, String scrapRequestId, String assetCode, String assetName,
                           String targetCode, String targetName, String status, String processorName,
                           Instant changedAt) {}

    static final class CorrectionUnavailable extends RuntimeException {}

    record ProxyExecution(String confirmationId, String businessType, String businessId, String itemId,
                          String assetCode, String status, String processorName, Instant recordedReceiptAt,
                          Instant executedAt) {}

    static final class ProxyExecutionUnavailable extends RuntimeException {}
}
