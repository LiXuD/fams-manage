package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.masterdata.RequisitionMasterDataPort;
import com.fams.requisition.RequisitionWorkflowRepository.DemandRow;
import com.fams.requisition.RequisitionWorkflowRepository.Header;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RequisitionSourcePolicyTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionReadRepository read = mock(RequisitionReadRepository.class);
    private final RequisitionWorkflowRepository workflow = mock(RequisitionWorkflowRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionMasterDataPort references = mock(RequisitionMasterDataPort.class);
    private final RequisitionService service = new RequisitionService(db, read, workflow, new ObjectMapper(),
            Clock.systemUTC(), actors, references);
    private final Header header = new Header(1, 0, 2, 7, "WAREHOUSE_PROCESSING", "{}", "REQUISITION", null, 3L, 4L);

    @ParameterizedTest
    @CsvSource({"0,0,0,2,COMPLETED", "0,0,1,1,PARTIALLY_COMPLETED", "0,0,2,0,PARTIALLY_COMPLETED",
            "0,0,1,0,PARTIALLY_COMPLETED", "1,0,0,1,WAREHOUSE_PROCESSING", "1,1,0,0,WAITING_HANDOVER"})
    void statusAggregatesAcrossAllDemandLines(long pending, long handover, long cancelled, long completed,
            String expected) {
        var rows = List.of(line(0, 0, 0, 1, 1), line(pending, handover, cancelled, completed, 2));
        when(workflow.demands(1)).thenReturn(rows);
        String state = ReflectionTestUtils.invokeMethod(service, "state", 1L);
        assertThat(state).isEqualTo(expected);
    }

    @Test
    void fullyCancelledAndUnfulfillableRequestsAreDistinct() {
        var allCancelled = List.of(line(0, 0, 2, 0, 2));
        var mixed = List.of(line(0, 0, 1, 0, 2));
        when(workflow.demands(1)).thenReturn(allCancelled).thenReturn(mixed);
        String cancelled = ReflectionTestUtils.invokeMethod(service, "state", 1L);
        String unavailable = ReflectionTestUtils.invokeMethod(service, "state", 1L);
        assertThat(cancelled).isEqualTo("CANCELLED");
        assertThat(unavailable).isEqualTo("UNFULFILLABLE");
    }

    private DemandRow line(long pending, long handover, long cancelled, long completed, long requested) {
        var row = mock(DemandRow.class);
        when(row.requestedQuantity()).thenReturn(requested);
        when(row.pendingAllocationQuantity()).thenReturn(pending);
        when(row.pendingHandoverQuantity()).thenReturn(handover);
        when(row.cancelledQuantity()).thenReturn(cancelled);
        when(row.completedQuantity()).thenReturn(completed);
        return row;
    }

    @Test
    void followupQuantityIsBoundToOneSourceAndLatestRequest() {
        var row = mock(DemandRow.class);
        when(row.unfulfillableQuantity()).thenReturn(1L);
        when(workflow.lockDemand(3, 4)).thenReturn(row);
        var ref = new RequisitionInput.Reference(1, 0);
        var item = new RequisitionInput.Demand(ref, "spec", null, null, "use", LocalDate.EPOCH, "PERSONAL",
                ref, ref, ref, 1);
        assertThatThrownBy(() -> source(item, item)).hasMessage("REQUISITION_SOURCE_QUANTITY_EXCEEDED");
        when(row.unfulfillableQuantity()).thenReturn(0L, 1L);
        assertThatThrownBy(() -> source(item)).hasMessage("REQUISITION_SOURCE_QUANTITY_EXCEEDED");
        when(workflow.lockLatestFollowup(4)).thenReturn(null, 8L, 1L);
        assertThatThrownBy(() -> source(item)).hasMessage("REQUISITION_FOLLOWUP_SUPERSEDED");
        assertThatThrownBy(() -> source(item)).hasMessage("REQUISITION_FOLLOWUP_SUPERSEDED");
        assertThatCode(() -> source(item)).doesNotThrowAnyException();
    }

    private void source(RequisitionInput.Demand... lines) {
        ReflectionTestUtils.invokeMethod(service, "checkSource", header, new RequisitionInput.Draft(List.of(lines)));
    }

    @Test
    void approvalMustBelongToCurrentRequestAndVersion() {
        var draft = new Header(1, 0, 2, 7, "DRAFT", "{}", "REQUISITION", null, null, null);
        var demand = mock(DemandRow.class);
        assertThatThrownBy(() -> approve(draft, demand)).hasMessage("REQUISITION_NOT_APPROVED");
        assertThatThrownBy(() -> approve(header, demand)).hasMessage("REQUISITION_APPROVAL_MISSING");
        when(workflow.hasApprovedDecision(1, 2)).thenReturn(true);
        when(demand.requestId()).thenReturn(3L, 1L);
        assertThatThrownBy(() -> approve(header, demand)).hasMessage("REQUISITION_APPROVAL_MISSING");
        assertThatCode(() -> approve(header, demand)).doesNotThrowAnyException();
    }

    private void approve(Header request, DemandRow demand) {
        ReflectionTestUtils.invokeMethod(service, "requireApprovedScope", request, demand);
    }

    @Test
    void missingOrDisabledReferencePreventsFollowupCreation() {
        var actor = mock(RequisitionActorContext.Actor.class);
        var current = new RequisitionActorContext.Current(7, "reader", 8, 9, Set.of(Role.EMPLOYEE));
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(read.isVisible(current, 1)).thenReturn(true);
        when(workflow.lockHeader(1)).thenReturn(header);
        var demand = mock(DemandRow.class);
        when(demand.unfulfillableQuantity()).thenReturn(1L);
        when(workflow.lockDemand(1, 2)).thenReturn(demand);
        when(workflow.lockLatestFollowup(2)).thenReturn(null);
        var ref = mock(RequisitionMasterDataPort.MasterReference.class);
        when(ref.status()).thenReturn("DISABLED");
        when(references.current(anyString(), anyLong(), eq(true))).thenReturn(null, ref);
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> service.followup(actor, 1, 2, 0, "key")).hasMessage("REQUISITION_REFERENCE_CHANGED");
        }
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"EMPLOYEE,8,9", "DEPARTMENT_ASSET_MANAGER,,9", "ASSET_ADMIN,,"})
    void employeeChoicesUseOnlyPermittedScope(Role role, Long person, Long org) {
        var actor = mock(RequisitionActorContext.Actor.class);
        when(actors.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(7, "user", 8, 9, Set.of(role)));
        service.catalog(actor, "employee", 1, 20);
        verify(references).choices("employee", person, org, 1, 20);
    }

    @Test
    void missingReferenceAndUnclaimedRequestCannotAuthorizeProcessing() {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "reference", "employee", null))
                .hasMessage("REQUISITION_REFERENCE_REQUIRED");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "reference", "employee",
                new RequisitionInput.Reference(1, 2))).isInstanceOf(RequisitionFailure.class);
        when(workflow.hasApprovedDecision(1, 2)).thenReturn(true);
        var current = mock(RequisitionActorContext.Current.class);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "owner", current, header, false))
                .hasMessage("REQUISITION_OWNED_BY_ANOTHER");
        verifyNoInteractions(db);
    }

    @Test
    void depletedDemandAndMissingBorrowDateAreRejected() {
        var input = new RequisitionInput.Allocation(new RequisitionInput.Reference(1, 0), null, null);
        var demand = mock(DemandRow.class);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "lockPredecessor", input, 1L, 2L, demand))
                .hasMessage("REQUISITION_QUANTITY_EXCEEDED");
        var draft = new RequisitionInput.Draft(List.of(), "BORROW", null);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "borrowDate", draft, "{\"timezone\":\"UTC\"}"))
                .hasMessage("LOAN_RETURN_DATE_INVALID");
    }

    @Test
    void targetOrganizationAndParameterSnapshotAreRequired() {
        var ref = new RequisitionInput.Reference(1, 0);
        var input = new RequisitionInput.Demand(ref, "spec", null, null, "purpose", LocalDate.EPOCH,
                "PERSONAL", ref, ref, ref, 1);
        var draft = new RequisitionInput.Draft(List.of(input));
        var current = new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN));
        when(references.current(anyString(), any(Long.class), eq(true)))
                .thenReturn(new RequisitionMasterDataPort.MasterReference(1, "record", "ACTIVE", 0, 1L));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "createDraft", current, draft, null, null, null))
                .hasMessage("REQUISITION_PARAMETERS_UNAVAILABLE");
        var row = mock(DemandRow.class);
        when(row.targetOrganizationId()).thenReturn(2L);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "revalidateTargets", List.of(row)))
                .hasMessage("REQUISITION_TARGET_ORGANIZATION_MISMATCH");
    }

    @ParameterizedTest
    @CsvSource({"PERSONAL,8,", "SHARED,,8"})
    void approvedChangeWritesOnlyTheSelectedCustodian(String custody, Long personal, Long shared) {
        var employee = new RequisitionInput.Reference(8, 0);
        var ref = new RequisitionInput.Reference(1, 0);
        var input = new RequisitionInput.Demand(ref, "spec", null, null, "purpose", LocalDate.EPOCH,
                custody, ref, employee, ref, 1);
        var draft = new RequisitionInput.Draft(List.of(input));
        var current = new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN));
        when(references.current(anyString(), any(Long.class), eq(true)))
                .thenReturn(new RequisitionMasterDataPort.MasterReference(1, "record", "ACTIVE", 0, 1L));
        var request = new Header(1, 0, 2, 7, "PENDING_ADMIN_DECISION", "{}", "REQUISITION", null, null, null);
        when(workflow.lockHeader(1)).thenReturn(request);
        var prior = line(1, 0, 0, 0, 1);
        when(workflow.demands(1)).thenReturn(List.of(prior));
        ReflectionTestUtils.invokeMethod(service, "applyApprovedChange", new RequisitionInput.Decision("APPROVED", ""),
                current, draft, 1L, request);
        var writes = org.mockito.Mockito.mockingDetails(db).getInvocations().stream()
                .filter(call -> call.getArgument(0, String.class).contains("UPDATE fams_requisition_demand")).toList();
        assertThat(writes).hasSize(1);
        Object[] values = writes.getFirst().getArguments();
        assertThat(values[12]).isEqualTo(personal);
        assertThat(values[13]).isEqualTo(shared);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectedChangeOnlyQueuesWarehouseClaimWhenNoActiveOwner(boolean claimed) {
        var actor = mock(RequisitionActorContext.Actor.class);
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        var current = new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN));
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(read.isVisible(current, 1)).thenReturn(true);
        var request = new Header(1, 0, 2, 7, "PENDING_ADMIN_DECISION", "{}", "REQUISITION", null, null, null);
        when(workflow.lockHeader(1)).thenReturn(request);
        when(workflow.lockPendingProposal(1, 2)).thenReturn(
                new RequisitionWorkflowRepository.Proposal(3, 1, "{\"demands\":[],\"requestType\":\"REQUISITION\"}"));
        when(workflow.hasActiveOwnership(1)).thenReturn(claimed);
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(10L);
        var summary = mock(RequisitionReadRepository.SummaryRow.class);
        when(summary.id()).thenReturn(1L);
        when(read.summary(1)).thenReturn(summary);
        var result = service.decide(actor, 1, 0, "key", new RequisitionInput.Decision("REJECTED", "保留原单"));
        assertThat(result.id()).isEqualTo("1");
        verify(db, times(claimed ? 0 : 1)).update(contains("INSERT INTO fams_todo"), any(Object[].class));
    }
}
