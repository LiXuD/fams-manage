package com.fams.scrap;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.Role;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ScrapDispositionBranchTest extends ScrapReviewFixture {
    private final UUID attachment = UUID.randomUUID();

    @BeforeEach
    void executed() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        request("STANDALONE", "EXECUTED", 5L, "{}");
    }

    @Test
    void missingOrReassignedDispositionCannotBeCompleted() {
        reject("SCRAP_PROCESSOR_REQUIRED", () -> complete(NOW));
        pending(6);
        reject("SCRAP_PROCESSOR_REQUIRED", () -> complete(NOW));
        verifyNoInteractions(assets, db);
    }

    @Test
    void occurrenceMustBeWithinExecutionWindowAndAtMillisecondPrecision() {
        pending(5);
        reject("SCRAP_DISPOSITION_DATE_INVALID", () -> complete(EXECUTED.minusMillis(1)));
        reject("SCRAP_DISPOSITION_DATE_INVALID", () -> complete(NOW.plusMillis(1)));
        reject("SCRAP_DISPOSITION_DATE_INVALID", () -> complete(EXECUTED.plusNanos(1)));
        verifyNoInteractions(assets, db);
    }

    @Test
    void staleOperatorAtWindowStartCannotWriteDisposition() {
        pending(5);
        reject("SCRAP_DISPOSITION_OPERATOR_CHANGED", () -> complete(EXECUTED));
        verify(assets).requireDispositionAsset(2, 7, "A01", null);
        verifyNoInteractions(db, evidence);
    }

    @ParameterizedTest
    @CsvSource({"0,SCRAP_DISPOSITION_CHANGED", "1,SCRAP_DISPOSITION_TODO_CHANGED"})
    void lostConditionalWritePreventsAuditAndReceipt(int updated, String code) {
        pending(5);
        when(reviews.lockOperatorName(11, 12)).thenReturn("经办人");
        when(evidence.clean("SCRAP_DISPOSITION", 1, 5, attachment)).thenReturn(true);
        when(db.update(startsWith("UPDATE fams_scrap_disposition"), anyString(), eq(NOW), eq(1L)))
                .thenReturn(updated);
        reject(code, () -> complete(NOW));
        verify(db, times(updated)).update(startsWith("UPDATE fams_todo"), eq(NOW), eq(1L), eq(5L));
        verify(db, never()).update(startsWith("INSERT INTO fams_audit_event"), any(Object[].class));
    }

    private void pending(long processor) {
        when(reviews.lockDisposition(1)).thenReturn(
                new ScrapReviewRepository.Disposition(processor, "PENDING_DISPOSITION", 3));
    }

    private void complete(Instant occurred) {
        var input = new ScrapReviewService.DispositionCompletion(9L, 8L, "A01", null, occurred,
                METHOD, "接收方", 11L, 12L, List.of(attachment));
        service.completeDisposition(actor, 1, 3, key, input);
    }
}
