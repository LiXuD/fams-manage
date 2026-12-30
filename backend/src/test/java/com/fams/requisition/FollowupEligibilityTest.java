package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class FollowupEligibilityTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionReadRepository read = mock(RequisitionReadRepository.class);
    private final RequisitionWorkflowRepository workflow = mock(RequisitionWorkflowRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current =
            new RequisitionActorContext.Current(7, "warehouse", 8, 9, Set.of(Role.WAREHOUSE_OPERATOR));
    private final RequisitionService service = new RequisitionService(db, read, workflow, new ObjectMapper(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), actors, null);
    private final RequisitionWorkflowRepository.Header source = mock(RequisitionWorkflowRepository.Header.class);
    private final RequisitionWorkflowRepository.DemandRow demand = mock(RequisitionWorkflowRepository.DemandRow.class);

    @BeforeEach
    void visibleSource() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(read.isVisible(current, 1)).thenReturn(true);
        when(workflow.lockHeader(1)).thenReturn(source);
        when(source.creatorAccountId()).thenReturn(7L);
        when(workflow.lockDemand(1, 2)).thenReturn(demand);
        when(workflow.demands(1)).thenReturn(List.of(demand));
    }

    @Test
    void satisfiedDemandDoesNotAllowDisputeOrFollowup() {
        var reason = new RequisitionInput.Reason("review");
        assertThatThrownBy(() -> service.dispute(actor, 1, 0, "key", reason))
                .hasMessage("REQUISITION_NO_UNFULFILLED_DEMAND");
        assertThatThrownBy(() -> service.followup(actor, 1, 2, 0, "key"))
                .hasMessage("REQUISITION_NO_UNFULFILLED_DEMAND");
        verify(workflow, never()).lockLatestFollowup(2);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"REJECTED,1,0", "CANCELLED,0,1", "DRAFT,0,0"})
    void outstandingOrCompletedWorkCannotBeBypassedViaInvisibleFollowup(String status, long completed, long handover) {
        when(demand.unfulfillableQuantity()).thenReturn(1L);
        when(workflow.lockLatestFollowup(2)).thenReturn(3L);
        var latest = mock(RequisitionWorkflowRepository.Header.class);
        when(workflow.lockHeader(3)).thenReturn(latest);
        when(latest.requestStatus()).thenReturn(status);
        var previous = mock(RequisitionWorkflowRepository.DemandRow.class);
        when(previous.completedQuantity()).thenReturn(completed);
        when(previous.pendingHandoverQuantity()).thenReturn(handover);
        when(workflow.demands(3)).thenReturn(List.of(previous));
        assertThatThrownBy(() -> service.followup(actor, 1, 2, 0, "key")).hasMessage("REQUISITION_UNAVAILABLE");
        verify(read).isVisible(current, 3);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void onlyDraftCanBeSubmitted() {
        when(source.requestStatus()).thenReturn("REJECTED");
        assertThatThrownBy(() -> service.submit(actor, 1, 0, "key")).hasMessage("REQUISITION_STATE_CONFLICT");
        verify(db, never()).update(anyString(), any(Object[].class));
    }
}
