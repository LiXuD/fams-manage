package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ImmutableDemandChangeTest {
    private final RequisitionWorkflowRepository workflow = mock(RequisitionWorkflowRepository.class);
    private final RequisitionService service = new RequisitionService(null, null, workflow, new ObjectMapper(),
            Clock.systemUTC(), null, null);

    @BeforeEach
    void originalDemand() {
        var header = mock(RequisitionWorkflowRepository.Header.class);
        when(header.requestType()).thenReturn("REQUISITION");
        when(workflow.lockHeader(1)).thenReturn(header);
        var row = mock(RequisitionWorkflowRepository.DemandRow.class);
        when(row.categoryId()).thenReturn(1L);
        when(row.targetOrganizationId()).thenReturn(2L);
        when(row.employeeId()).thenReturn(3L);
        when(row.targetLocationId()).thenReturn(4L);
        when(row.custodyType()).thenReturn("PERSONAL");
        when(row.pendingHandoverQuantity()).thenReturn(1L);
        when(row.completedQuantity()).thenReturn(1L);
        when(row.unfulfillableQuantity()).thenReturn(1L);
        when(row.cancelledQuantity()).thenReturn(1L);
        when(row.requestedQuantity()).thenReturn(5L);
        when(workflow.demands(1)).thenReturn(List.of(row));
    }

    @ParameterizedTest
    @CsvSource({"9,2,3,4,PERSONAL,4", "1,9,3,4,PERSONAL,4", "1,2,9,4,PERSONAL,4",
            "1,2,3,9,PERSONAL,4", "1,2,3,4,SHARED,4", "1,2,3,4,PERSONAL,3"})
    void fulfilledUnitsCannotBeReducedOrRetargeted(long category, long org, long person, long place,
            String custody, int quantity) {
        var next = new RequisitionInput.Demand(ref(category), "型号", null, null, "办公", LocalDate.EPOCH,
                custody, ref(org), ref(person), ref(place), quantity);
        var change = new RequisitionInput.Draft(List.of(next), null, null);
        assertThatThrownBy(() -> validate(change)).isInstanceOf(RequisitionFailure.class)
                .hasMessage("REQUISITION_CHANGE_IMMUTABLE_FULFILLMENT");
    }

    @Test
    void unfulfilledRemainderMayBeReducedButRequestTypeAndReturnDateAreFixed() {
        var demand = new RequisitionInput.Demand(ref(1), "型号", null, null, "办公", LocalDate.EPOCH,
                "PERSONAL", ref(2), ref(3), ref(4), 4);
        assertThatCode(() -> validate(new RequisitionInput.Draft(List.of(demand), null, null)))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> validate(new RequisitionInput.Draft(List.of(), null, null)))
                .hasMessage("REQUISITION_CHANGE_LINE_COUNT");
        assertThatThrownBy(() -> validate(new RequisitionInput.Draft(List.of(demand), "BORROW", null)))
                .hasMessage("LOAN_DATE_REQUIRES_EXTENSION");
        assertThatThrownBy(() -> validate(new RequisitionInput.Draft(List.of(demand), null, LocalDate.EPOCH)))
                .hasMessage("LOAN_DATE_REQUIRES_EXTENSION");
    }

    private RequisitionInput.Reference ref(long id) {
        return new RequisitionInput.Reference(id, 1);
    }

    private void validate(RequisitionInput.Draft input) {
        ReflectionTestUtils.invokeMethod(service, "validateChange", 1L, input);
    }
}
