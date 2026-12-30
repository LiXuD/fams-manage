package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.business.BorrowRequestDatePort;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class LoanExtensionPermissionTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final LoanRepository repository = mock(LoanRepository.class);
    private final BorrowRequestDatePort requests = mock(BorrowRequestDatePort.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final LoanService service = new LoanService(db, repository, new ObjectMapper(), Clock.systemUTC(),
            actors, requests);

    @BeforeEach
    void authenticated() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.id()).thenReturn(1L);
        when(current.employeeId()).thenReturn(2L);
    }

    @ParameterizedTest
    @CsvSource({",true", "3,true", "1,false"})
    void warehouseRoleAndAssignmentAreBothRequiredForNonCreator(Long owner, boolean warehouse) {
        var snapshot = new BorrowRequestDatePort.BorrowRequestSnapshot(3, "BORROW", "WAITING_HANDOVER",
                LocalDate.of(2026, 1, 1), "{}", 1);
        when(requests.snapshot(4)).thenReturn(snapshot);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(warehouse);
        when(db.queryForList(contains("ownership"), eq(Long.class), eq(4L)))
                .thenReturn(owner == null ? List.of() : List.of(owner));
        reject(true, "LOAN_FORBIDDEN");
    }

    @ParameterizedTest
    @CsvSource({"false,8,LOAN_NOT_FOUND", "true,8,LOAN_NOT_FOUND", "true,5,LOAN_FORBIDDEN"})
    void departmentVisibilityDoesNotGrantBorrowerRights(boolean manager, long organization, String code) {
        var loan = mock(LoanRepository.LoanRow.class);
        when(repository.lockLoan(4)).thenReturn(loan);
        when(loan.borrowerEmployeeId()).thenReturn(3L);
        when(loan.usingOrganizationId()).thenReturn(5L);
        when(current.has(Role.DEPARTMENT_ASSET_MANAGER)).thenReturn(manager);
        when(current.organizationId()).thenReturn(organization);
        reject(false, code);
    }

    private void reject(boolean before, String code) {
        var input = new LoanController.Extension(LocalDate.of(2027, 1, 1), "申请延期");
        assertThatThrownBy(() -> service.propose(actor, 4, before, 1, "key", input))
                .isInstanceOf(LoanFailure.class).hasMessage(code);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void assignedOperatorStillNeedsDateAfterBothPriorDueDateAndToday() {
        var old = LocalDate.of(2001, 1, 1);
        var snapshot = new BorrowRequestDatePort.BorrowRequestSnapshot(3, "BORROW", "WAITING_HANDOVER",
                old, "{\"timezone\":\"UTC\"}", 1);
        when(requests.snapshot(4)).thenReturn(snapshot);
        when(requests.outstanding(4)).thenReturn(snapshot);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(db.queryForList(contains("ownership"), eq(Long.class), eq(4L))).thenReturn(List.of(1L));
        for (var date : List.of(old, old.plusDays(1))) {
            var input = new LoanController.Extension(date, "申请延期");
            assertThatThrownBy(() -> service.propose(actor, 4, true, 1, "key", input))
                    .hasMessage("LOAN_RETURN_DATE_INVALID");
        }
        ReflectionTestUtils.invokeMethod(service, "target", 4L, true, false);
        verify(db, never()).update(anyString(), any(Object[].class));
    }
}
