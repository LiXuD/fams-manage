package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.business.BorrowRequestDatePort;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class LoanTargetFailureTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final LoanRepository loans = mock(LoanRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final BorrowRequestDatePort requests = mock(BorrowRequestDatePort.class);
    private final LoanService service = new LoanService(db, loans, new ObjectMapper(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), actors, requests);

    @BeforeEach
    void creator() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "creator", 8, 9, Set.of(Role.EMPLOYEE)));
    }

    @ParameterizedTest
    @CsvSource({"LOAN_TARGET_NOT_FOUND,404", "LOAN_TARGET_CHANGED,409"})
    void unavailableSourceDistinguishesMissingAndChanged(String code, int status) {
        when(requests.snapshot(1)).thenThrow(new IllegalStateException(code));
        reject(code, status);
        verify(requests, never()).outstanding(1);
    }

    @Test
    void expiryAtCurrentInstantDiscardsReceiptAndRechecksOpenRequest() {
        when(requests.snapshot(1)).thenReturn(snapshot(7));
        when(loans.lockReceipt(7, "loan:propose", "key")).thenReturn(new LoanRepository.ReceiptRow(4, "old", "{}"));
        when(db.queryForObject(contains("SELECT expires_at"), eq(Timestamp.class), eq(4L)))
                .thenReturn(Timestamp.from(Instant.EPOCH));
        when(requests.outstanding(1)).thenThrow(new IllegalStateException("LOAN_TARGET_CHANGED"));
        reject("LOAN_TARGET_CHANGED", 409);
        verify(db).update("DELETE FROM fams_idempotency_record WHERE id=?", 4L);
        verify(requests).outstanding(1);
    }

    @Test
    void adminCanReachDateValidationEvenWhenNotCreator() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN)));
        when(requests.snapshot(1)).thenReturn(snapshot(3));
        when(requests.outstanding(1)).thenReturn(snapshot(3));
        reject("LOAN_RETURN_DATE_INVALID", 400);
    }

    private BorrowRequestDatePort.BorrowRequestSnapshot snapshot(long creator) {
        return new BorrowRequestDatePort.BorrowRequestSnapshot(creator, "BORROW", "WAITING_HANDOVER",
                LocalDate.EPOCH, "{\"timezone\":\"UTC\"}", 1);
    }

    private void reject(String code, int status) {
        var input = new LoanController.Extension(LocalDate.EPOCH, "申请延期");
        var failure = assertThrows(LoanFailure.class, () -> service.propose(actor, 1, true, 1, "key", input));
        assertThat(failure.status()).isEqualTo(status);
        assertThat(failure.getMessage()).isEqualTo(code);
        verify(db, never()).update(contains("INSERT INTO"), any(Object[].class));
    }
}
