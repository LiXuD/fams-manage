package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WorkbenchScopeBoundaryTest {
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final WorkbenchExecutionMapper mapper = mock(WorkbenchExecutionMapper.class);
    private final WorkbenchExecutionService execution =
            new WorkbenchExecutionService(new WorkbenchExecutionRepository(mapper), actors);

    private void authorize(Role role) {
        when(actors.revalidateLocked(actor))
                .thenReturn(new RequisitionActorContext.Current(7, "reader", 8, 9, Set.of(role)));
    }

    @Test
    void unrelatedRoleCannotRequestOrResolveAssistance() {
        authorize(Role.TECH_ASSISTANT);
        assertThatThrownBy(() -> execution.requestAssetAssistance(actor, "A"))
                .isInstanceOf(WorkbenchExecutionService.AssetAssistanceUnavailable.class);
        assertThatThrownBy(() -> execution.resolveAssistance(actor, 1))
                .isInstanceOf(WorkbenchTodoService.Forbidden.class);
        verifyNoInteractions(mapper);
    }

    @Test
    void departmentManagerCanReuseActiveAssistanceWithinOrganization() {
        authorize(Role.DEPARTMENT_ASSET_MANAGER);
        var command = new AssetExecutionAssistance("A", 8, 9, true);
        when(mapper.hasActiveAssetAssistance(command)).thenReturn(true);
        execution.requestAssetAssistance(actor, "A");
        assertThatThrownBy(() -> execution.requestAssetAssistance(actor, "B"))
                .isInstanceOf(WorkbenchExecutionService.AssetAssistanceUnavailable.class);
    }

    @Test
    void zeroAffectedRowsRequireMatchingActiveOrResolvedRecord() {
        authorize(Role.WAREHOUSE_OPERATOR);
        var type = WorkbenchExecutionService.BusinessType.REPAIR;
        var command = new WorkbenchExecutionAssistance("REPAIR", 12, 7, 21);
        when(mapper.hasActiveAssistance(command)).thenReturn(true);
        execution.requestAssistance(actor, type, 12, 21);
        assertThatThrownBy(() -> execution.requestAssistance(actor, type, 12, 22))
                .isInstanceOf(WorkbenchExecutionService.AssistanceUnavailable.class);
        authorize(Role.ASSET_ADMIN);
        when(mapper.isResolvedAssistance(11)).thenReturn(true);
        execution.resolveAssistance(actor, 11);
        assertThatThrownBy(() -> execution.resolveAssistance(actor, 12))
                .isInstanceOf(WorkbenchExecutionService.AssetAssistanceUnavailable.class);
    }

    @Test
    void filteredExecutionPageHidesLookaheadRecord() {
        authorize(Role.WAREHOUSE_OPERATOR);
        var time = LocalDateTime.of(2026, 1, 1, 12, 0);
        var row = new WorkbenchExecutionRow("REPAIR", "21", null, "R", "OPEN", "CLAIM", "OPEN", "7", "w", time);
        when(mapper.list(7, "MINE", "REPAIR", 1, 2)).thenReturn(List.of(row, row));
        var page = execution.list(actor, WorkbenchExecutionService.Queue.MINE,
                WorkbenchExecutionService.BusinessType.REPAIR, 2, 1);
        assertThat(page.more()).isTrue();
        assertThat(page.items()).extracting(WorkbenchExecutionService.Execution::businessId).containsExactly("21");
        assertThat(execution.list(actor, WorkbenchExecutionService.Queue.ALL, null, 1, 1).more()).isFalse();
    }

    @Test
    void filteredApprovalPageHidesLookaheadRecord() {
        authorize(Role.ASSET_ADMIN);
        var repository = mock(WorkbenchApprovalRepository.class);
        var approvals = new WorkbenchApprovalService(repository, actors);
        var row = new WorkbenchApprovalRow("SCRAP", "15", null, "S", "OPEN", LocalDateTime.of(2026, 1, 1, 0, 0));
        when(repository.list("PENDING", "SCRAP", 2, 2)).thenReturn(List.of(row, row));
        var queue = WorkbenchApprovalService.Queue.PENDING;
        var page = approvals.list(actor, queue, WorkbenchApprovalService.BusinessType.SCRAP, 3, 1);
        assertThat(page.more()).isTrue();
        assertThat(page.items()).extracting(WorkbenchApprovalService.Approval::businessId).containsExactly("15");
        assertThat(approvals.list(actor, queue, null, 1, 1).more()).isFalse();
    }
}
