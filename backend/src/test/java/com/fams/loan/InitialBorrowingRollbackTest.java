package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

class InitialBorrowingRollbackTest {
    private final LoanRepository loans = mock(LoanRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final LoanInitialPort port = new LoanInitialPort(db, loans);
    private final UUID batch = UUID.randomUUID();

    @Test
    void datesMustBeCompleteOrderedAndBorrowingCannotStartInTheFuture() {
        var date = LocalDate.EPOCH;
        invalid(null, date);
        invalid(date, null);
        invalid(date.plusDays(1), date.plusDays(2));
        invalid(date, date);
        verifyNoInteractions(db);
    }

    private void invalid(LocalDate borrowed, LocalDate due) {
        assertThatThrownBy(() -> port.open(1, 2, 3, batch, 2, borrowed, due, LocalDate.EPOCH, 4, Instant.EPOCH))
                .hasMessage("ASSET_IMPORT_BORROW_DATE_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"RECEIPT,true,OPEN,0", "INITIAL_IMPORT,false,OPEN,0",
            "INITIAL_IMPORT,true,RETURNED,0", "INITIAL_IMPORT,true,OPEN,1"})
    void rollbackCannotVoidForeignOrChangedBorrowing(String type, boolean sameBatch, String status, long version) {
        var row = new LoanRepository.InitialBorrowingRow(type, sameBatch ? batch.toString() : "other", status, version);
        when(loans.lockInitialBorrowing(1)).thenReturn(List.of(row)).thenReturn(List.of(row, row));
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> port.cancel(1, batch, Instant.EPOCH)).hasMessage("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        }
        verifyNoInteractions(db);
    }
}
