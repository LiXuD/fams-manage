package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RequisitionReceiptReplayTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionReadRepository read = mock(RequisitionReadRepository.class);
    private final RequisitionWorkflowRepository workflow = mock(RequisitionWorkflowRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current =
            new RequisitionActorContext.Current(7, "warehouse", 8, 9, Set.of(Role.WAREHOUSE_OPERATOR));
    private final RequisitionService service = new RequisitionService(db, read, workflow, new ObjectMapper(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), actors, null);

    @BeforeEach
    void validReceiptWindow() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(read.isVisible(current, 1)).thenReturn(true);
        when(db.queryForObject(contains("SELECT expires_at"), eq(Timestamp.class), eq(4L)))
                .thenReturn(Timestamp.from(Instant.EPOCH.plusSeconds(1)));
    }

    @Test
    void creatorCommandsReuseReceiptWithoutReopeningWorkflow() {
        var reason = new RequisitionInput.Reason("review");
        var ref = new RequisitionInput.Reference(1, 0);
        var demand = new RequisitionInput.Demand(ref, "spec", null, null, "purpose", java.time.LocalDate.EPOCH,
                "PERSONAL", ref, ref, ref, 1);
        var draft = new RequisitionInput.Draft(List.of(demand));
        replay("revise:1:0", draft, () -> service.revise(actor, 1, 0, "key", draft));
        replay("submit:1:0", Map.of(), () -> service.submit(actor, 1, 0, "key"));
        replay("cancel:1:0", reason, () -> service.cancel(actor, 1, 0, "key", reason));
        replay("dispute:1:0", reason, () -> service.dispute(actor, 1, 0, "key", reason));
        replay("followup:1:2:0", Map.of(), () -> service.followup(actor, 1, 2, 0, "key"));
        when(read.isVisible(current, 1)).thenReturn(false);
        assertThatThrownBy(() -> service.submit(actor, 1, 0, "key")).hasMessage("REQUISITION_UNAVAILABLE");
    }

    @Test
    void warehouseRetriesDoNotReassignOrAllocateAgain() {
        var allocation = new RequisitionInput.Allocation(new RequisitionInput.Reference(4, 1), null, null);
        var shortage = new RequisitionInput.Unfulfillable(1, "SHORTAGE", "reason");
        replay("claim:1:0", Map.of(), () -> service.claim(actor, 1, 0, "key"));
        replay("allocate:1:2:0", allocation, () -> service.allocate(actor, 1, 2, 0, "key", allocation));
        replay("unfulfillable:1:2:0", shortage, () -> service.unfulfillable(actor, 1, 2, 0, "key", shortage));
        verify(workflow, never()).lockOwner(anyLong());
    }

    private void replay(String prefix, Object input, Supplier<RequisitionViews.Detail> command) {
        String hash = ReflectionTestUtils.invokeMethod(service, "digest", prefix, input);
        String operation = "requisition:" + prefix.substring(0, prefix.indexOf(':'));
        var prior = new RequisitionWorkflowRepository.Replay(4, 1, hash,
                "{\"id\":\"1\",\"requestVersion\":1,\"version\":2,\"requestStatus\":\"DRAFT\"}");
        when(workflow.lockReplay(7, operation, "key")).thenReturn(prior);
        assertThat(command.get().id()).isEqualTo("1");
        verify(workflow, never()).lockHeader(anyLong());
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void changeProposalReplaysWithoutReopeningApproval() {
        var draft = new RequisitionInput.Draft(List.of());
        replay("change:1:0", draft, () -> service.proposeChange(actor, 1, 0, "key", draft));
    }

    @Test
    void changeNeedsApprovalAndShortageNeedsAKnownReason() {
        var draft = new RequisitionInput.Draft(List.of());
        var row = mock(RequisitionWorkflowRepository.Header.class);
        when(row.id()).thenReturn(1L);
        when(row.requestStatus()).thenReturn("DRAFT");
        when(workflow.lockHeader(1)).thenReturn(row);
        assertThatThrownBy(() -> service.proposeChange(actor, 1, 0, "key", draft))
                .hasMessage("REQUISITION_NOT_APPROVED");
        when(row.requestStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(workflow.hasApprovedDecision(1, 0)).thenReturn(true);
        when(workflow.lockOwner(1)).thenReturn(new RequisitionWorkflowRepository.Assignment(3, 7));
        var demand = mock(RequisitionWorkflowRepository.DemandRow.class);
        when(demand.requestId()).thenReturn(1L);
        when(demand.pendingAllocationQuantity()).thenReturn(2L);
        when(workflow.lockDemand(1, 2)).thenReturn(demand);
        for (String reason : List.of("UNKNOWN", "OTHER")) {
            var input = new RequisitionInput.Unfulfillable(1, reason, " ");
            assertThatThrownBy(() -> service.unfulfillable(actor, 1, 2, 0, "key", input))
                    .hasMessage("REQUISITION_UNFULFILLABLE_INVALID");
        }
    }
}
