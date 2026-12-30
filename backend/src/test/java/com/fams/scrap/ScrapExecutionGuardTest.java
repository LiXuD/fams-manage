package com.fams.scrap;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.Role;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class ScrapExecutionGuardTest extends ScrapReviewFixture {
    private enum Step { ORIGINAL, CORRECTION, REVERSAL, RECOVERY }

    private static final String EVIDENCE = "0123456789";
    private static final String INVALID = "SCRAP_PHYSICAL_EVIDENCE_INVALID";

    @BeforeEach
    void processing() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        request("STANDALONE", "PROCESSING", 5L, "{}");
        when(followUps.lockCorrectionProcessors(1)).thenReturn(List.of(5L));
        when(followUps.lockRequestStatus(3)).thenReturn(Optional.of("RESTORE_REQUIRED"));
        when(followUps.reversalRequestId(1)).thenReturn(Optional.of(3L));
        when(followUps.lockExecutedSource(3)).thenReturn(Optional.of("STANDALONE"));
        when(followUps.lockDisposition(3, "PENDING_DISPOSITION")).thenReturn(true);
        when(followUps.recoveryRequestId(1)).thenReturn(Optional.of(3L));
        when(followUps.lockExecutedRequest(3)).thenReturn(true);
        when(followUps.lockDisposition(3, "LOSS_WRITTEN_OFF")).thenReturn(true);
        configure("PROCESSING", 9, 7, 8, 10);
    }

    private void configure(String status, long version, long asset, long ownership, long lock) {
        when(followUps.lockCorrection(1)).thenReturn(Optional.of(new ScrapFollowUpRepository.Correction(
                3, 2, version, asset, lock, status, 4, 11, ownership, EXECUTED)));
        when(followUps.lockReversal(1)).thenReturn(Optional.of(new ScrapFollowUpRepository.Reversal(
                3, 2, version, asset, status, 4, 11, ownership, 5L, EXECUTED)));
        when(followUps.lockRecovery(1)).thenReturn(Optional.of(new ScrapFollowUpRepository.Recovery(
                3, 2, version, asset, status, 4, 11, ownership, 5L, 6, EXECUTED)));
    }

    @ParameterizedTest
    @EnumSource(Step.class)
    void rejectInvalidPhysicalEvidenceBeforeAnyWrite(Step step) {
        reject(INVALID, () -> execute(step, NOW, false, EVIDENCE, 11));
        reject(INVALID, () -> execute(step, NOW, true, null, 11));
        reject(INVALID, () -> execute(step, NOW, true, " 123456789 ", 11));
        reject(INVALID, () -> execute(step, null, true, EVIDENCE, 11));
        reject(INVALID, () -> execute(step, EXECUTED.minusMillis(1), true, EVIDENCE, 11));
        reject(INVALID, () -> execute(step, NOW.plusMillis(2001), true, EVIDENCE, 11));
        reject(INVALID, () -> execute(step, NOW.plusNanos(1), true, EVIDENCE, 11));
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @EnumSource(Step.class)
    void exactTimeBoundsReachNextGuard(Step step) {
        String code = step == Step.ORIGINAL ? "SCRAP_DISPOSITION_CUSTODIAN_CHANGED"
                : "SCRAP_" + step + "_TARGET_CHANGED";
        reject(code, () -> execute(step, EXECUTED, true, EVIDENCE, 12));
        reject(code, () -> execute(step, NOW.plusSeconds(2), true, EVIDENCE, 12));
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"CLOSED,9,7,8", "PROCESSING,8,7,8", "PROCESSING,9,6,8", "PROCESSING,9,7,9"})
    void eachFollowUpRequiresProcessingAndMatchingVersions(String status, long version, long asset, long ownership) {
        configure(status, version, asset, ownership, 10);
        for (var step : List.of(Step.CORRECTION, Step.REVERSAL, Step.RECOVERY)) {
            reject("SCRAP_" + step + "_CHANGED", () -> execute(step, NOW, true, EVIDENCE, 11));
        }
        verifyNoInteractions(db);
    }

    @Test
    void missingProcessorAndStaleLockCannotReleaseCorrection() {
        when(followUps.lockCorrectionProcessors(1)).thenReturn(List.of());
        reject("SCRAP_CORRECTION_NOT_FOUND", () -> run(Step.CORRECTION));
        when(followUps.lockCorrectionProcessors(1)).thenReturn(List.of(5L));
        configure("PROCESSING", 9, 7, 8, 99);
        reject("SCRAP_CORRECTION_CHANGED", () -> run(Step.CORRECTION));
        verifyNoInteractions(db);
    }

    @Test
    void sourceAndDispositionMustStillAllowFollowUp() {
        when(followUps.lockRequestStatus(3)).thenReturn(Optional.of("CLOSED"));
        reject("SCRAP_CORRECTION_CHANGED", () -> run(Step.CORRECTION));
        when(followUps.lockExecutedSource(3)).thenReturn(Optional.of("LOSS"));
        reject("SCRAP_REVERSAL_CHANGED", () -> run(Step.REVERSAL));
        when(followUps.lockExecutedSource(3)).thenReturn(Optional.of("REPAIR"));
        when(followUps.lockDisposition(3, "PENDING_DISPOSITION")).thenReturn(false);
        reject("SCRAP_REVERSAL_CHANGED", () -> run(Step.REVERSAL));
        when(followUps.lockExecutedRequest(3)).thenReturn(false);
        reject("SCRAP_RECOVERY_CHANGED", () -> run(Step.RECOVERY));
        when(followUps.lockExecutedRequest(3)).thenReturn(true);
        when(followUps.lockDisposition(3, "LOSS_WRITTEN_OFF")).thenReturn(false);
        reject("SCRAP_RECOVERY_CHANGED", () -> run(Step.RECOVERY));
        verifyNoInteractions(db);
    }

    @Test
    void failedConditionalUpdatesDoNotRecordCompletion() {
        reject("SCRAP_ASSET_OR_LOCK_CHANGED", () -> run(Step.CORRECTION));
        reject("SCRAP_REVERSAL_CHANGED", () -> run(Step.REVERSAL));
        verify(db, never()).update(startsWith("UPDATE fams_scrap_request"), any(Object[].class));
        verify(db, never()).update(startsWith("UPDATE fams_scrap_reversal"), any(Object[].class));
    }

    private void run(Step step) {
        execute(step, NOW, true, EVIDENCE, 11);
    }

    private void execute(Step step, Instant occurred, boolean verified, String evidenceText, long locationVersion) {
        switch (step) {
            case ORIGINAL -> service.execute(actor, 1, 9, key, new ScrapReviewService.Execution(
                    7L, 10L, 8L, "A01", null, 4L, locationVersion, 6L, 1L, occurred, verified, evidenceText, METHOD, null));
            case CORRECTION -> service.executeCorrection(actor, 1, 9, key, new ScrapReviewService.CorrectionExecution(
                    7L, 10L, 8L, locationVersion, "A01", null, occurred, verified, evidenceText));
            case REVERSAL -> service.executeReversal(actor, 1, 9, key, new ScrapReviewService.ReversalExecution(
                    7L, 8L, locationVersion, "A01", null, occurred, verified, evidenceText));
            case RECOVERY -> service.executeRecovery(actor, 1, 9, key, new ScrapReviewService.RecoveryExecution(
                    7L, 8L, locationVersion, "A01", null, occurred, verified, evidenceText));
        }
    }
}
