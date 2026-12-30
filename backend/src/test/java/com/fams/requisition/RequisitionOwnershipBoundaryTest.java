package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class RequisitionOwnershipBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionReadRepository read = mock(RequisitionReadRepository.class);
    private final RequisitionWorkflowRepository workflow = mock(RequisitionWorkflowRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionWorkflowRepository.Header header = mock(RequisitionWorkflowRepository.Header.class);
    private final RequisitionService service = new RequisitionService(db, read, workflow, new ObjectMapper(),
            Clock.systemUTC(), actors, null);

    @BeforeEach
    void visibleRequest() {
        var operator = new RequisitionActorContext.Current(7, "warehouse", 8, 9, Set.of(Role.WAREHOUSE_OPERATOR));
        when(actors.revalidateLocked(actor)).thenReturn(operator);
        when(read.isVisible(operator, 1)).thenReturn(true);
        when(header.id()).thenReturn(1L);
        when(workflow.lockHeader(1)).thenReturn(header);
    }

    @Test
    void inventoryRequiresBothRecordsAndApprovalBeforeReadingStock() {
        when(workflow.lockHeader(1)).thenReturn(null, header);
        assertThatThrownBy(this::inventory).hasMessage("REQUISITION_UNAVAILABLE");
        assertThatThrownBy(this::inventory).hasMessage("REQUISITION_UNAVAILABLE");
        var demand = mock(RequisitionWorkflowRepository.DemandRow.class);
        when(workflow.lockDemand(1, 2)).thenReturn(demand);
        when(demand.categoryId()).thenReturn(4L);
        when(header.requestStatus()).thenReturn("DRAFT", "WAREHOUSE_PROCESSING");
        assertThatThrownBy(this::inventory).hasMessage("REQUISITION_NOT_APPROVED");
        verify(read, never()).inventory(4, 10, 20);
        var page = service.inventory(actor, 1, 2, 3, 10);
        verify(read).inventory(4, 10, 20);
        assertThat(page.page()).isEqualTo(3);
        assertThat(page.items()).isEmpty();
    }

    private void inventory() {
        service.inventory(actor, 1, 2, 3, 10);
    }

    @Test
    void cancellationRequiresCreatorCancellableStatusAndNoPendingChange() {
        when(header.creatorAccountId()).thenReturn(9L, 7L);
        when(header.requestStatus()).thenReturn("COMPLETED", "DRAFT");
        when(workflow.hasPendingChange(1)).thenReturn(true);
        assertThatThrownBy(this::cancel).hasMessage("REQUISITION_FORBIDDEN");
        assertThatThrownBy(this::cancel).hasMessage("REQUISITION_STATE_CONFLICT");
        assertThatThrownBy(this::cancel).hasMessage("REQUISITION_APPROVED_CHANGE_PENDING");
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private void cancel() {
        service.cancel(actor, 1, 0, "k", new RequisitionInput.Reason("cancel"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "PARTIALLY_COMPLETED", "UNFULFILLABLE"})
    void completedWorkCannotAcquireNewOwner(String status) {
        when(header.requestStatus()).thenReturn(status);
        assertThatThrownBy(() -> service.claim(actor, 1, 0, "k")).hasMessage("REQUISITION_ALREADY_FINISHED");
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void existingAssignmentRejectsAnotherOperator() {
        when(header.requestStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(workflow.lockOwner(1)).thenReturn(new RequisitionWorkflowRepository.Assignment(6, 8));
        assertThatThrownBy(() -> service.claim(actor, 1, 0, "k")).hasMessage("REQUISITION_OWNED_BY_ANOTHER");
        verify(db, never()).update(anyString(), any(Object[].class));
    }
}
