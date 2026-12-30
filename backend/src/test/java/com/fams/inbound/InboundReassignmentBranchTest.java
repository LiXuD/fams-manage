package com.fams.inbound;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class InboundReassignmentBranchTest {
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final InboundReassignmentRepository repository = mock(InboundReassignmentRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InboundReassignmentService service = new InboundReassignmentService(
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
                    new InboundReassignmentRepository.TargetAccount(7L, status, mustReset));
        }
        reject("INBOUND_PROCESSOR_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"6,2", "5,1"})
    void staleOwnerOrSameProcessorCannotReassign(long processor, long ownership) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(repository.lockTargetAccount(5L)).thenReturn(
                new InboundReassignmentRepository.TargetAccount(7L, "ENABLED", false));
        when(repository.lockEligibleOperator(5L, 7L)).thenReturn(true);
        when(repository.lockReceipt(1L)).thenReturn(
                new InboundReassignmentRepository.Receipt(3, "WAREHOUSE_PROCESSING"));
        when(repository.lockOwners(1L)).thenReturn(List.of(
                new InboundReassignmentRepository.Owner(1, processor, ownership, null, null)));
        reject("INBOUND_OWNERSHIP_CHANGED");
    }

    private void reject(String code) {
        var input = new InboundReassignmentController.Reassignment(5, 1, "交接", "已复核", true, List.of());
        assertThatThrownBy(() -> service.reassign(actor, 1, 3, "key", input))
                .isInstanceOf(InboundFailure.class).hasMessage(code);
        verifyNoInteractions(db);
    }
}
