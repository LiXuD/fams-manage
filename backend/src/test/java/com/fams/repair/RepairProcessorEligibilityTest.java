package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetRepairPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.loan.LoanRepairPort;
import com.fams.loan.LoanReturnRepairPort;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class RepairProcessorEligibilityTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RepairReadRepository reads = mock(RepairReadRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final RequisitionActorContext identities = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final LoanReturnRepairPort returned = mock(LoanReturnRepairPort.class);
    private final LoanRepairPort loans = mock(LoanRepairPort.class);
    private final RepairService repairs = new RepairService(db, reads, null, json, Clock.systemUTC(), identities,
            mock(AssetRepairPort.class), loans, returned, null, null, null, null);
    private final UUID key = UUID.randomUUID();
    private final RepairReassignmentController.Input input = new RepairReassignmentController.Input(
            3, json.createObjectNode(), true, "人员调整", "原经办人暂时无法继续办理");

    @BeforeEach
    void administrator() {
        when(identities.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "admin", 2, 3, Set.of(Role.ASSET_ADMIN)));
    }

    @Test
    void targetMustBeEnabledWithCurrentWarehouseRole() {
        String code = "REPAIR_PROCESSOR_INVALID";
        reject(code);
        when(reads.lockedProcessorAccount(3)).thenReturn(new RepairReadRows.ProcessorAccount(4L, "DISABLED", false),
                new RepairReadRows.ProcessorAccount(4L, "ENABLED", true),
                new RepairReadRows.ProcessorAccount(4L, "ENABLED", false));
        reject(code);
        reject(code);
        reject(code);
        verifyNoInteractions(db);
    }

    @Test
    void reassignmentRequiresActiveApprovalAndDifferentProcessor() {
        when(reads.lockedProcessorAccount(3)).thenReturn(new RepairReadRows.ProcessorAccount(4L, "ENABLED", false));
        when(reads.lockedProcessorEligibility(3, 4L)).thenReturn(true);
        var header = mock(RepairReadRows.Header.class);
        when(reads.lockedHeader(1)).thenReturn(header);
        String code = "REPAIR_NOT_PROCESSING";
        when(header.repairStatus()).thenReturn("COMPLETED");
        reject(code);
        when(header.repairStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(header.processorAccountId()).thenReturn(null);
        reject(code);
        when(header.processorAccountId()).thenReturn(3L);
        reject(code);
        when(header.approvalSnapshotJson()).thenReturn("{}");
        reject("REPAIR_OWNERSHIP_CHANGED");
        verifyNoInteractions(db);
    }

    private void reject(String code) {
        assertThatThrownBy(() -> repairs.reassign(actor, 1, 0, key, input))
                .isInstanceOf(RepairFailure.class).hasMessage(code);
    }

    @Test
    void retryOnceOnlyForTransientLockFailureAndKeepIdempotencyKey() {
        var service = mock(RepairService.class);
        var controller = new RepairReassignmentController(service, identities);
        when(identities.capture()).thenReturn(actor);
        var conflict = new CannotAcquireLockException("busy");
        when(service.reassign(actor, 1, 0, key, input)).thenThrow(conflict);
        assertThatThrownBy(() -> controller.reassign(1, 0, key, input)).isSameAs(conflict);
        verify(service, times(2)).reassign(actor, 1, 0, key, input);
    }

    @Test
    void damagedReturnSubmissionRequiresConsistentSourceAndClosedBorrowing() {
        var invalid = new RepairInput.ReturnSourceSubmission(1, 2, "设备故障", "OTHER");
        assertThatThrownBy(() -> repairs.submitReturned(actor, 3, 0, key, invalid)).hasMessage("REPAIR_IMPACT_INVALID");
        var valid = new RepairInput.ReturnSourceSubmission(1, 2, "设备故障", "LOW");
        var source = mock(LoanReturnRepairPort.Context.class);
        when(returned.pending(3)).thenReturn(source);
        assertThatThrownBy(() -> repairs.submitReturned(actor, 3, 0, key, valid)).hasMessage("REPAIR_RETURN_SOURCE_CHANGED");
        when(source.lockVersion()).thenReturn(2L);
        when(source.assetId()).thenReturn(4L);
        when(loans.open(4)).thenReturn(new LoanRepairPort.Context(5, 1, 2, 3, LocalDate.EPOCH));
        assertThatThrownBy(() -> repairs.submitReturned(actor, 3, 0, key, valid)).hasMessage("REPAIR_LOAN_CHANGED");
        verifyNoInteractions(db);
    }
}
