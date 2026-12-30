package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

class LoanRecoveryIdentityTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final LoanRepository loans = mock(LoanRepository.class);
    private final LoanLossPort loss = new LoanLossPort(db, loans, mock(LoanReminderService.class));
    private final LoanRepairPort repair = new LoanRepairPort(db, loans);
    private final LoanRepository.OpenBorrowingRow row = new LoanRepository.OpenBorrowingRow(1, 2, 3, 4, LocalDate.EPOCH);

    @Test
    void ambiguousBorrowingCannotBeUsedForTermination() {
        when(loans.lockOpenBorrowing(5, 3, 4)).thenReturn(List.of(row, row));
        assertThat(loss.openBorrowing(5, 3, 4)).isEmpty();
        assertThatThrownBy(() -> loss.requireOpenBorrowing(5, 3, 4)).hasMessage("LOSS_LOAN_IDENTITY_CHANGED");
        when(db.queryForList(contains("FROM fams_loan"), eq(Long.class), eq(5L))).thenReturn(List.of(1L));
        assertThat(loss.hasOpenBorrowing(5)).isTrue();
        assertThat(loss.hasOpenBorrowing(6)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"BORROWED,0,3,4", "BORROWED,2,3,4", "BORROWED,1,9,4", "BORROWED,1,3,9", "IN_STOCK,1,3,4"})
    void recoveryRequiresConsistentLifecycleAndBorrower(String state, int count, long borrower, long organization) {
        when(loans.lockOpenBorrowing(5)).thenReturn(java.util.Collections.nCopies(count, row));
        assertThatThrownBy(() -> loss.requireRecovery(5, state, borrower, organization))
                .hasMessage("LOSS_LOAN_IDENTITY_CHANGED");
    }

    @Test
    void rejectedTerminationDoesNotCloseLoanTodos() {
        assertThatThrownBy(() -> loss.terminateLost(5, 3, 4, 1, 2, Instant.EPOCH))
                .hasMessage("LOSS_LOAN_IDENTITY_CHANGED");
        verify(db, never()).update(contains("UPDATE fams_todo"), any(Object[].class));
    }

    @Test
    void repairCannotCloseChangedBorrowingOrRecordFalseReturn() {
        when(loans.lockOpenBorrowing(5)).thenReturn(List.of(row));
        assertThatThrownBy(() -> repair.requireUnchanged(5, null, LocalDate.EPOCH)).hasMessage("REPAIR_LOAN_CHANGED");
        var context = new LoanRepairPort.Context(1, 2, 3, 4, LocalDate.EPOCH);
        assertThatThrownBy(() -> repair.closeForRepairInbound(5, context, 2L, 7, 8, Instant.EPOCH, Instant.EPOCH))
                .hasMessage("REPAIR_LOAN_CHANGED");
        verify(db, never()).update(contains("INSERT INTO"), any(Object[].class));
    }
}
