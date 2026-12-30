package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class DemandEnvelopeTest {
    private final RequisitionInput.Demand item = mock(RequisitionInput.Demand.class);

    @Test
    void demandCountMustBeBetweenOneAndFifty() {
        String code = "REQUISITION_DEMAND_INVALID";
        reject(null, code);
        reject(new RequisitionInput.Draft(null, null, null), code);
        reject(new RequisitionInput.Draft(List.of(), null, null), code);
        reject(new RequisitionInput.Draft(Collections.nCopies(51, item), null, null), code);
        assertThatCode(() -> validate(new RequisitionInput.Draft(Collections.nCopies(50, item), null, null)))
                .doesNotThrowAnyException();
    }

    @Test
    void onlyBorrowingRequiresReturnDate() {
        var date = LocalDate.of(2027, 1, 1);
        var items = List.of(item);
        String code = "LOAN_RETURN_DATE_INVALID";
        reject(new RequisitionInput.Draft(items, "OTHER", null), code);
        reject(new RequisitionInput.Draft(items, "REQUISITION", date), code);
        reject(new RequisitionInput.Draft(items, "BORROW", null), code);
        assertThatCode(() -> validate(new RequisitionInput.Draft(items, "BORROW", date))).doesNotThrowAnyException();
    }

    private void reject(RequisitionInput.Draft input, String code) {
        assertThatThrownBy(() -> validate(input)).isInstanceOf(RequisitionFailure.class).hasMessage(code);
    }

    private void validate(RequisitionInput.Draft input) {
        ReflectionTestUtils.invokeMethod(RequisitionService.class, "validateDemandEnvelope", input);
    }
}
