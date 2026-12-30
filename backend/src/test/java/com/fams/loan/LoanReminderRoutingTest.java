package com.fams.loan;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class LoanReminderRoutingTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final LoanRepository repository = mock(LoanRepository.class);
    private final LoanReminderService service = new LoanReminderService(db, repository, new ObjectMapper(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

    @Test
    void schedulerAdvancesFromLastIdAndStopsAfterEmptyPage() {
        var reminders = mock(LoanReminderService.class);
        when(db.queryForList(contains("FROM fams_loan"), eq(Long.class), eq(0L))).thenReturn(List.of(1L, 3L));
        when(db.queryForList(contains("FROM fams_loan"), eq(Long.class), eq(3L))).thenReturn(List.of(8L));
        new LoanReminderScheduler(db, reminders).refresh();
        var order = inOrder(reminders);
        order.verify(reminders).refresh(1);
        order.verify(reminders).refresh(3);
        order.verify(reminders).refresh(8);
        order.verifyNoMoreInteractions();
        verify(db).queryForList(contains("FROM fams_loan"), eq(Long.class), eq(8L));
    }

    @Test
    void removedLoanHasNoReminderSideEffects() {
        service.refresh(1);
        verifyNoInteractions(db);
    }

    @Test
    void scrappedAssetOnlyClosesOutstandingTodos() {
        loan("SCRAPPED", "LOST");
        service.refresh(1);
        verify(db).update(contains("UPDATE fams_todo"), eq(Timestamp.from(Instant.EPOCH)), eq(1L), isNull(), isNull());
        verify(db, never()).update(contains("INSERT INTO"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE,false,NONE,DUE_TODAY", "DISABLED,true,NONE,DUE_TODAY", "ACTIVE,true,LOST,LOST_LIABILITY"})
    void adminReceivesUnassignedAndLostLiabilities(String status, boolean account, String exception, String type) {
        loan("BORROWED", exception);
        when(db.queryForList(contains("fams_system_account"), eq(Long.class), eq(3L)))
                .thenReturn(account ? List.of(5L) : List.of());
        when(db.queryForObject(contains("fams_employee"), eq(String.class), eq(3L))).thenReturn(status);
        service.refresh(1);
        verify(db).update(contains("INSERT INTO fams_todo"), eq("ASSET_ADMIN"), isNull(),
                eq(1L), eq(type), eq(Timestamp.from(Instant.EPOCH)));
    }

    private void loan(String lifecycle, String exception) {
        var row = mock(LoanRepository.LoanRow.class);
        when(row.assetId()).thenReturn(2L);
        when(row.borrowerEmployeeId()).thenReturn(3L);
        when(row.parameterSnapshotJson()).thenReturn("{\"timezone\":\"UTC\"}");
        when(row.expectedReturnDate()).thenReturn(LocalDate.EPOCH);
        when(row.relationStatus()).thenReturn("OPEN");
        when(repository.findLockedLoan(1)).thenReturn(Optional.of(row));
        when(repository.lockReminderAsset(2)).thenReturn(new LoanRepository.AssetRow("A", "asset", lifecycle, exception, 1));
    }
}
