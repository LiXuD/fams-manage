package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RequisitionReassignmentBranchTest {
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final RequisitionReassignmentRepository repository = mock(RequisitionReassignmentRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionReassignmentService service = new RequisitionReassignmentService(
            db, repository, actors, null, new ObjectMapper(), Clock.systemUTC());

    @BeforeEach
    void authenticated() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
    }

    @ParameterizedTest
    @CsvSource({"MISSING,false", "DISABLED,false", "ENABLED,true"})
    void ineligibleProcessorCannotTakeOwnership(String status, boolean mustReset) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        if (!"MISSING".equals(status)) {
            when(repository.lockTargetAccount(5L)).thenReturn(
                    new RequisitionReassignmentRepository.TargetAccount(7L, status, mustReset));
        }
        reject("REQUISITION_PROCESSOR_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"6,2", "5,1"})
    void staleOwnerOrSameProcessorCannotReassign(long processor, long ownership) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(repository.lockTargetAccount(5L)).thenReturn(
                new RequisitionReassignmentRepository.TargetAccount(7L, "ENABLED", false));
        when(repository.lockEligibleOperator(5L, 7L)).thenReturn(true);
        when(repository.lockHeader(1L)).thenReturn(
                new RequisitionReassignmentRepository.Header(3, "WAREHOUSE_PROCESSING"));
        when(repository.lockOwners(1L)).thenReturn(List.of(
                new RequisitionReassignmentRepository.Owner(1, processor, ownership)));
        reject("REQUISITION_OWNERSHIP_CHANGED");
    }

    private void reject(String code) {
        var input = new RequisitionReassignmentController.Reassignment(5, 1, "交接", "已复核", true, List.of());
        assertThatThrownBy(() -> service.reassign(actor, 1, 3, "key", input))
                .isInstanceOf(RequisitionFailure.class).hasMessage(code);
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"WAITING_DELIVERY,0", "WAITING_DELIVERY,2", "CANCELLED,1", "RECEIVED,1"})
    void liveLockCountMustMatchAllocationState(String state, int locks) {
        var row = new RequisitionReassignmentRepository.Allocation(2, 0, state, 3, 4, 5L);
        when(repository.lockAllocations(1)).thenReturn(List.of(row));
        when(repository.lockActiveAssetLinks(1, row)).thenReturn(java.util.Collections.nCopies(locks, 7L));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "checks", 1L))
                .hasMessage("REQUISITION_ASSET_LOCK_CONFLICT");
    }

    @Test
    void declarationRequiresProcessingOwnerVersionAndMatchingReplay() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(current.id()).thenReturn(7L);
        var input = new RequisitionUnavailabilityController.Input(2L, "无法处理");
        when(repository.lockHeader(1)).thenReturn(new RequisitionReassignmentRepository.Header(3, "COMPLETED"),
                new RequisitionReassignmentRepository.Header(3, "WAITING_HANDOVER"));
        assertThatThrownBy(() -> service.declareUnavailable(actor, 1, 3, "key", input))
                .hasMessage("REQUISITION_NOT_PROCESSING");
        assertThatThrownBy(() -> service.declareUnavailable(actor, 1, 3, "key", input))
                .hasMessage("REQUISITION_OWNERSHIP_CHANGED");
        when(repository.lockOwners(1)).thenReturn(List.of(new RequisitionReassignmentRepository.Owner(1, 7, 1)))
                .thenReturn(List.of(new RequisitionReassignmentRepository.Owner(1, 7, 2)));
        assertThatThrownBy(() -> service.declareUnavailable(actor, 1, 3, "key", input))
                .hasMessage("REQUISITION_OWNERSHIP_CHANGED");
        when(repository.lockDeclarationReply(7, "key"))
                .thenReturn(new RequisitionReassignmentRepository.StoredReply("different", "{}"));
        assertThatThrownBy(() -> service.declareUnavailable(actor, 1, 3, "key", input))
                .hasMessage("REQUISITION_IDEMPOTENCY_CONFLICT");
        verifyNoInteractions(db);
    }
}
