package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.loan.LoanRepairPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RepairDecisionPolicyTest {
    private final LoanRepairPort loans = mock(LoanRepairPort.class);
    private final ObjectMapper json = new ObjectMapper();
    private final RepairService service = new RepairService(mock(JdbcTemplate.class), mock(RepairReadRepository.class),
            null, json, Clock.systemUTC(), null, null, loans, null, null, null, null, null);

    @ParameterizedTest
    @CsvSource({"PENDING,,,", "APPROVE,OTHER,,", "REJECT,INTERNAL_NO_COST,,",
            "APPROVE,INTERNAL_NO_COST,NO_COST,", "APPROVE,INTERNAL_NO_COST,,1.00"})
    void approvalCannotSmuggleFactoryTermsIntoInternalRepair(String result, String method,
            String policy, String limit) {
        var input = new RepairInput.Decision(result, method, "核对维修范围", policy, limit);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(RepairService.class,
                "validateApprovalScope", input, "APPROVE".equals(result), false))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_APPROVAL_SCOPE_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"1,2,3,PERSONAL,false,true", "1,2,3,SHARED,true,true", "1,2,3,SHARED,false,false",
            "9,2,3,PERSONAL,true,false", "1,9,3,SHARED,true,false", "1,2,9,SHARED,true,false"})
    void actualAndApprovedReceiversEnforceSameAccountEmployeeAndOrganization(
            long account, long employee, long org, String custody, boolean manager, boolean allowed) {
        var current = new RequisitionActorContext.Current(1, "user", 2, 3,
                Set.of(manager ? Role.DEPARTMENT_ASSET_MANAGER : Role.EMPLOYEE));
        var target = json.createObjectNode().put("receiverAccountId", account).put("employeeId", employee)
                .put("organizationId", org).put("custodyType", custody);
        Boolean receiver = ReflectionTestUtils.invokeMethod(service, "isReturnReceiver", current, target.toString());
        Boolean approved = ReflectionTestUtils.invokeMethod(service, "matchesApprovedReceiver",
                current, account, employee, org, custody);
        assertThat(receiver).isEqualTo(allowed);
        assertThat(approved).isEqualTo(allowed);
    }

    @Test
    void loanMustExistExactlyWhenBorrowedAndMatchOriginalCustody() {
        var input = new RepairInput.Submission(1, 0, "设备损坏", "LOW", Instant.EPOCH);
        var frozen = json.createObjectNode().put("lifecycle", "BORROWED");
        Runnable check = () -> ReflectionTestUtils.invokeMethod(service, "checkSourceLoan", input, frozen);
        assertThatThrownBy(check::run).hasMessage("REPAIR_LOAN_CHANGED");
        var loan = new LoanRepairPort.Context(1, 2, 3, 4, LocalDate.EPOCH);
        when(loans.open(1)).thenReturn(loan);
        assertThatThrownBy(check::run).hasMessage("REPAIR_LOAN_CHANGED");
        frozen.put("responsibleEmployeeId", "3");
        assertThatThrownBy(check::run).hasMessage("REPAIR_LOAN_CHANGED");
        frozen.put("usingOrganizationId", "4");
        LoanRepairPort.Context result = ReflectionTestUtils.invokeMethod(service, "checkSourceLoan", input, frozen);
        assertThat(result).isEqualTo(loan);
        frozen.put("lifecycle", "IN_USE");
        assertThatThrownBy(check::run).hasMessage("REPAIR_LOAN_CHANGED");
    }

    @Test
    void inPlaceMaintenanceRequiresApprovedScopeAndSameCardVersion() {
        var input = new RepairInput.InPlace(1, 0, 0, "A", 2, true, "设备未离开原保管人处");
        var row = mock(RepairReadRows.Header.class);
        Runnable check = () -> ReflectionTestUtils.invokeMethod(service, "verifyInPlaceHandling", 1L, input, row, false);
        assertThatThrownBy(check::run).hasMessage("REPAIR_IN_PLACE_NOT_ALLOWED");
        when(row.assetVersion()).thenReturn(1L);
        when(row.allowedMethod()).thenReturn("OTHER");
        assertThatThrownBy(check::run).hasMessage("REPAIR_IN_PLACE_NOT_ALLOWED");
    }
}
