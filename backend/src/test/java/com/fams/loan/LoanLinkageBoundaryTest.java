package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class LoanLinkageBoundaryTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 1);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final LoanRepository loans = mock(LoanRepository.class);
    private final AssetReturnRepository returns = mock(AssetReturnRepository.class);
    private final LoanReturnRepairPort repairs = new LoanReturnRepairPort(db, returns, Clock.systemUTC());
    private final LoanRepairPort borrowing = new LoanRepairPort(db, loans);

    @ParameterizedTest
    @CsvSource({"REQUISITION,1,2,1", "BORROW,9,2,1", "BORROW,1,9,1", "BORROW,1,2,2"})
    void receiptMustMatchApprovedRequestAndDate(String type, long asset, long request, int days) {
        var json = new ObjectMapper();
        var source = json.createObjectNode().put("requestType", type).put("assetId", asset).put("requestId", request)
                .put("expectedReturnDate", DATE.plusDays(days).toString());
        doAnswer(call -> {
            DataClassRowMapper<?> mapper = call.getArgument(1);
            return json.treeToValue(source, mapper.getMappedClass());
        }).when(db).queryForObject(contains("FROM fams_requisition_allocation"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(3L));
        assertThatThrownBy(() -> open(DATE.plusDays(1))).isInstanceOf(IllegalStateException.class)
                .hasMessage("LOAN_RECEIPT_SOURCE_CHANGED");
        verify(db, never()).update(startsWith("INSERT"), any(Object[].class));
    }

    @Test
    void missingOrNonFutureDueDateDoesNotLockReceipt() {
        assertThatThrownBy(() -> open(null)).hasMessage("LOAN_RETURN_DATE_INVALID");
        assertThatThrownBy(() -> open(DATE)).hasMessage("LOAN_RETURN_DATE_INVALID");
        verifyNoInteractions(db);
    }

    private void open(LocalDate due) {
        new LoanReceiptPort(db).open(1, 4, 5, 2, 3, DATE, due, "{}", Instant.EPOCH);
    }

    @ParameterizedTest
    @CsvSource({"9,2,3,4", "1,9,3,4", "1,2,9,4", "1,2,3,9"})
    void frozenBorrowerOrganizationAndVersionMustAllMatch(long id, long version, long employee, long org) {
        var frozen = new LoanRepairPort.Context(1, 2, 3, 4, DATE);
        when(loans.lockOpenBorrowing(5)).thenReturn(
                List.of(new LoanRepository.OpenBorrowingRow(id, version, employee, org, DATE)));
        assertThatThrownBy(() -> borrowing.requireIdentity(5, frozen, 2L)).hasMessage("REPAIR_LOAN_CHANGED");
    }

    @Test
    void missingAndAmbiguousOpenLoansCannotBeSubstituted() {
        var frozen = new LoanRepairPort.Context(1, 2, 3, 4, DATE);
        assertThat(borrowing.requireIdentity(5, null, null)).isNull();
        assertThatThrownBy(() -> borrowing.requireIdentity(5, null, 2L)).hasMessage("REPAIR_LOAN_CHANGED");
        assertThatThrownBy(() -> borrowing.requireIdentity(5, frozen, 2L)).hasMessage("REPAIR_LOAN_CHANGED");
        var row = new LoanRepository.OpenBorrowingRow(1, 2, 3, 4, DATE);
        when(loans.lockOpenBorrowing(5)).thenReturn(List.of(row)).thenReturn(List.of(row, row));
        assertThatThrownBy(() -> borrowing.requireIdentity(5, null, null)).hasMessage("REPAIR_LOAN_CHANGED");
        assertThatThrownBy(() -> borrowing.open(5)).hasMessage("REPAIR_LOAN_CHANGED");
    }

    @ParameterizedTest
    @CsvSource({"LOSS,PENDING,,COMPLETED,DAMAGED", "REPAIR,CLOSED,,COMPLETED,DAMAGED",
            "REPAIR,PENDING,7,COMPLETED,DAMAGED", "REPAIR,PENDING,,OPEN,DAMAGED", "REPAIR,PENDING,,COMPLETED,NORMAL"})
    void pendingRepairRequiresUnclaimedDamageOnCompletedReturn(
            String type, String state, Long link, String status, String result) {
        when(returns.lockRepairSource(1)).thenReturn(new AssetReturnRepository.RepairSourceRow(2, 3, 4, null, 5,
                "破损", type, state, link, status, result, DATE.atStartOfDay(), 6L, 7L, "{}"));
        changed();
        verifyNoInteractions(db);
    }

    @Test
    void returnedBorrowingAndSingleLiveLockAreMandatory() {
        changed();
        when(returns.lockRepairSource(1)).thenReturn(new AssetReturnRepository.RepairSourceRow(2, 3, 4, 8L, 5,
                "破损", "REPAIR", "PENDING", null, "COMPLETED", "DAMAGED", LocalDateTime.MIN, 6L, 7L, "{}"));
        changed();
        when(db.queryForObject(contains("FROM fams_loan"), eq(Long.class), eq(8L), eq(4L))).thenReturn(1L);
        changed();
        when(returns.lockRepairSourceVersions(4, 1)).thenReturn(List.of(1L, 2L));
        changed();
    }

    private void changed() {
        assertThatThrownBy(() -> repairs.pending(1)).isInstanceOf(LoanRepairPort.Failure.class)
                .hasMessage("REPAIR_RETURN_SOURCE_CHANGED");
    }

    @Test
    void failedOwnershipTransferOrAlreadyDetachedRepairAbortsProgress() {
        var source = mock(LoanReturnRepairPort.Context.class);
        assertThatThrownBy(() -> repairs.adopt(source, 2)).hasMessage("REPAIR_RETURN_SOURCE_CHANGED");
        when(db.update(startsWith("UPDATE fams_return_followup"), any(Object[].class))).thenReturn(1);
        assertThatThrownBy(() -> repairs.adopt(source, 2)).hasMessage("REPAIR_RETURN_SOURCE_CHANGED");
        when(returns.lockLinkedRepairAsset(1, 2)).thenReturn(null).thenReturn(4L);
        assertThatThrownBy(() -> repairs.progress(1, 2, "CANCELLED", null)).hasMessage("REPAIR_RETURN_SOURCE_CHANGED");
        assertThatThrownBy(() -> repairs.progress(1, 2, "REJECTED", 5L)).hasMessage("REPAIR_RETURN_SOURCE_CHANGED");
    }
}
