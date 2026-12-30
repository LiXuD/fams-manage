package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.Role;
import com.fams.loss.LossScrapSourcePort;
import com.fams.repair.RepairFactoryService;
import com.fams.repair.RepairService;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

class ScrapTransitionRejectionTest extends ScrapReviewFixture {
    @ParameterizedTest
    @CsvSource({"UNKNOWN,dispose", "APPROVE,", "APPROVE,'  '"})
    void invalidDecisionCannotReachAssetPort(String result, String method) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var decision = new ScrapReviewService.Decision(7L, 10L, result, "reason", method);
        reject("SCRAP_DECISION_INVALID", () -> service.decide(actor, 1, 9, key, decision));
        verifyNoInteractions(assets);
    }

    @ParameterizedTest
    @CsvSource({"REPAIR,RESTORE_REQUIRED,9,7", "STANDALONE,EXECUTED,9,7",
            "STANDALONE,RESTORE_REQUIRED,8,7", "STANDALONE,RESTORE_REQUIRED,9,6"})
    void correctionRequiresStandaloneRestorationWithBothVersions(String source, String state, long version, long asset) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        request(source, state, 5L, "{}");
        var input = new ScrapReviewService.CorrectionRequest(asset, 10L, 11L, 1L, "reason");
        reject("SCRAP_CORRECTION_NOT_ALLOWED", () -> service.requestCorrection(actor, 1, version, key, input));
        verifyNoInteractions(assets);
    }

    @ParameterizedTest
    @CsvSource({"EMPLOYEE,5,SCRAP_REVERSAL_FORBIDDEN", "DEPARTMENT_ASSET_MANAGER,5,SCRAP_REVERSAL_FORBIDDEN",
            "EMPLOYEE,3,SCRAP_REVERSAL_NOT_ALLOWED", "DEPARTMENT_ASSET_MANAGER,3,SCRAP_REVERSAL_NOT_ALLOWED"})
    void reversalRequiresOriginalCreatorAndCurrentAsset(Role role, long account, String code) {
        when(current.has(role)).thenReturn(true);
        when(current.id()).thenReturn(account);
        request("STANDALONE", "EXECUTED", 5L, "{}");
        var input = new ScrapReviewService.ReversalRequest(6L, 11L, 1L, "reason");
        reject(code, () -> service.requestReversal(actor, 1, 9, key, input));
        verifyNoInteractions(assets);
    }

    @Test
    void cancellationCannotReleaseChangedLockAfterRestoration() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        request("STANDALONE", "PENDING_ADMIN_DECISION", 5L, "{}");
        var stale = new ScrapReviewService.Cancellation(6L, 10L, "reason");
        reject("SCRAP_CANCEL_NOT_ALLOWED", () -> service.cancel(actor, 1, 9, key, stale));
        verifyNoInteractions(assets);
        when(assets.restoreStandaloneCancellation(eq(2L), eq(7L), eq(1L), any(), eq(5L), eq(NOW))).thenReturn(true);
        var latest = new ScrapReviewService.Cancellation(7L, 10L, "reason");
        reject("SCRAP_ASSET_OR_LOCK_CHANGED", () -> service.cancel(actor, 1, 9, key, latest));
    }

    @Test
    void invalidCorrectionAndReversalCommandsStopBeforeLocking() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        reject("SCRAP_CORRECTION_INPUT_INVALID", () -> service.decideCorrection(actor, 1, 9, key,
                new ScrapReviewService.CorrectionDecision(7L, 10L, "OTHER", "reason")));
        reject("SCRAP_REVERSAL_INPUT_INVALID", () -> service.decideReversal(actor, 1, 9, key,
                new ScrapReviewService.ReversalDecision(7L, "OTHER", "reason")));
        verifyNoInteractions(followUps, assets);
    }

    @ParameterizedTest
    @ValueSource(strings = {"APPROVE", "REJECT"})
    void completedFollowupsCannotBeDecidedAgainOrClaimed(String result) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(followUps.lockCorrection(1)).thenReturn(Optional.of(new ScrapFollowUpRepository.Correction(
                2, 3, 9, 7, 10, "COMPLETED", 4, 1, 0, NOW)));
        when(followUps.lockRequestStatus(2)).thenReturn(Optional.of("RESTORE_REQUIRED"));
        when(followUps.reversalRequestId(1)).thenReturn(Optional.of(2L));
        when(followUps.lockExecutedSource(2)).thenReturn(Optional.of("STANDALONE"));
        when(followUps.lockReversal(1)).thenReturn(Optional.of(new ScrapFollowUpRepository.Reversal(
                2, 3, 9, 7, "COMPLETED", 4, 1, 0, 5L, NOW)));
        when(followUps.lockDisposition(2, "PENDING_DISPOSITION")).thenReturn(true);
        when(followUps.recoveryRequestId(1)).thenReturn(Optional.of(2L));
        when(followUps.lockExecutedRequest(2)).thenReturn(true);
        when(followUps.lockRecovery(1)).thenReturn(Optional.of(new ScrapFollowUpRepository.Recovery(
                2, 3, 9, 7, "COMPLETED", 4, 1, 0, 5L, 4, NOW)));
        when(followUps.lockDisposition(2, "LOSS_WRITTEN_OFF")).thenReturn(true);
        reject("SCRAP_CORRECTION_CHANGED", () -> service.decideCorrection(actor, 1, 9, key,
                new ScrapReviewService.CorrectionDecision(7L, 10L, result, "reason")));
        reject("SCRAP_REVERSAL_CHANGED", () -> service.decideReversal(actor, 1, 9, key,
                new ScrapReviewService.ReversalDecision(7L, result, "reason")));
        reject("SCRAP_RECOVERY_CHANGED", () -> service.decideRecovery(actor, 1, 9, key,
                new ScrapReviewService.RecoveryDecision(7L, result, "reason")));
        reject("SCRAP_CORRECTION_CHANGED", () -> service.claimCorrection(actor, 1, 9, key,
                new ScrapReviewService.CorrectionClaim(7L, 10L)));
        reject("SCRAP_REVERSAL_CHANGED", () -> service.claimReversal(actor, 1, 9, key,
                new ScrapReviewService.ReversalClaim(7L)));
        reject("SCRAP_RECOVERY_CHANGED", () -> service.claimRecovery(actor, 1, 9, key,
                new ScrapReviewService.RecoveryClaim(7L)));
    }

    @Test
    void missingRequestProcessorAndReleasedLockFailClosed() {
        reject("SCRAP_NOT_FOUND", () -> ReflectionTestUtils.invokeMethod(service, "lockRequest", 9L));
        reject("SCRAP_NOT_FOUND", () -> ReflectionTestUtils.invokeMethod(service, "requireExecutionProcessor", 9L, current));
        reject("SCRAP_ASSET_OR_LOCK_CHANGED", () -> ReflectionTestUtils.invokeMethod(
                service, "releaseExecutedLock", 1L, 2L, 10L, NOW));
        Instant instant = ReflectionTestUtils.invokeMethod(service, "instant", Timestamp.from(NOW));
        assertThat(instant).isEqualTo(NOW);
    }

    @ParameterizedTest
    @CsvSource({"EXECUTED,9,7", "PENDING_ADMIN_DECISION,8,7", "PENDING_ADMIN_DECISION,9,6"})
    void staleParentRejectsBeforeAssetLock(String status, long version, long asset) {
        request("STANDALONE", status, 5L, "{}");
        reject("SCRAP_REQUEST_CHANGED", () -> ReflectionTestUtils.invokeMethod(service, "guarded",
                1L, version, asset, 10L, "PENDING_ADMIN_DECISION"));
        verifyNoInteractions(assets);
    }

    @Test
    void recoveryTimeMustBeMillisecondPrecisionWithinTolerance() {
        var disposition = mock(ScrapReviewRepository.DispositionCompletion.class);
        when(disposition.snapshotJson()).thenReturn("{\"writtenOffAt\":\"" + EXECUTED + "\"}");
        var input = mock(ScrapReviewService.RecoveryRequest.class);
        for (var time : List.of(NOW.plusSeconds(3), NOW.plusNanos(1))) {
            when(input.foundAt()).thenReturn(time);
            reject("SCRAP_RECOVERY_FACTS_INVALID", () -> ReflectionTestUtils.invokeMethod(
                    service, "validateRecoveryFacts", disposition, input, NOW));
        }
        verifyNoInteractions(assets);
    }

    @Test
    void factoryEvidenceMustFallWithinDispatchAndObservation() {
        var input = mock(ScrapReviewService.FactoryExecution.class);
        var source = mock(RepairFactoryService.ScrapEvidence.class);
        when(source.dispatchedAt()).thenReturn(EXECUTED);
        when(source.observedAt()).thenReturn(NOW);
        for (var time : List.of(EXECUTED.minusSeconds(1), NOW.plusMillis(1), EXECUTED.plusNanos(1))) {
            when(input.occurredAt()).thenReturn(time);
            reject("SCRAP_FACTORY_DISPOSITION_TIME_INVALID", () -> ReflectionTestUtils.invokeMethod(
                    service, "validateFactoryEvidenceTime", input, source, false));
        }
    }

    @Test
    void duplicateDispositionEvidenceIsRejectedEvenBeforeReadingStorage() {
        var input = mock(ScrapReviewService.DispositionCompletion.class);
        when(input.evidenceObjectIds()).thenReturn(List.of(key, key));
        reject("SCRAP_DISPOSITION_EVIDENCE_INVALID", () -> ReflectionTestUtils.invokeMethod(
                service, "requireDispositionEvidence", input, 1L, current));
        verifyNoInteractions(evidence);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void followupAndCustodyLocksNeedExistingRows(boolean found) {
        when(db.queryForList(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(found ? List.of(1L) : List.of());
        var links = new ScrapFollowUpRepository(db);
        var checks = new ScrapReviewRepository(db);
        assertThat(links.lockExecutedRequest(1)).isEqualTo(found);
        assertThat(links.lockDisposition(1, "LOSS_WRITTEN_OFF")).isEqualTo(found);
        assertThat(checks.lockActiveCustodian(2, 3)).isEqualTo(found);
        assertThat(checks.lockOpenScrapBusinessLock(2, 1)).isEqualTo(found);
    }

    @ParameterizedTest
    @CsvSource({"5,true", "6,false"})
    void ordinaryEmployeeMayOnlyRequestOwnFollowup(long creator, boolean allowed) {
        var row = mock(ScrapReadRows.RequestRow.class);
        when(row.requestStatus()).thenReturn("EXECUTED");
        when(row.sourceType()).thenReturn("STANDALONE");
        when(row.creatorAccountId()).thenReturn(creator);
        assertThat(ScrapReadService.mayRequestReversal(current, row)).isEqualTo(allowed);
        assertThat(ScrapReadService.mayRequestRecovery(current, row)).isEqualTo(allowed);
    }

    @Test
    void factorySubmissionRequiresWarehouseRoleAndApprovedDisposition() {
        var submissions = new ScrapService(db, reviews, json, clock, actors, assets, losses, loans, repairs);
        var input = new ScrapService.RepairSubmission(7L, 8L, 9L, "原因", "现状", "回收");
        reject("SCRAP_ROLE_REQUIRED", () -> submissions.submitFromFactory(actor, 1, 2, 3, 4, 5, key, input));
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        var source = mock(RepairService.ScrapSource.class);
        when(source.contextJson()).thenReturn("{\"method\":\"销毁\"}");
        when(repairs.factoryScrapSource(actor, 1, 2, 3, 4, 5, 7, 8, 9)).thenReturn(source);
        reject("SCRAP_DISPOSITION_OUTSIDE_APPROVAL", () -> submissions.submitFromFactory(actor, 1, 2, 3, 4, 5, key, input));
        verifyNoInteractions(assets);
    }

    @Test
    void lostFactorySourceRequiresContinuingRepairCustody() {
        var submissions = new ScrapService(db, reviews, json, clock, actors, assets, losses, loans, repairs);
        var factory = new LossScrapSourcePort.FactorySource(4, 5, 6);
        var loss = new LossScrapSourcePort.ConfirmedLoss(2, "FACTORY_REPAIR", "{}", NOW, "{}", factory);
        when(losses.requireSubmissionEvidence(current, 1, 3)).thenReturn(loss);
        var input = new ScrapService.LossSubmission(7L, "原因", "已遗失", "核销");
        reject("SCRAP_SOURCE_OR_OWNERSHIP_CHANGED", () -> submissions.submitFromLoss(actor, 1, 3, key, input));
        verify(repairs).factoryLossScrap(4, 5, 2, 6);
    }

    @Test
    void legacyExecutionTimestampAndInvalidCatalogAreHandledSeparately() {
        Instant parsed = ReflectionTestUtils.invokeMethod(service, "instant", LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        assertThat(parsed).isEqualTo(NOW);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(ScrapReadRepository.class, "catalogScope", "other"))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void openLoanBlocksDirectRestorationAndLossCannotBePhysicallyReversed() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        request("LOSS", "EXECUTED", 5L, "{}");
        reject("SCRAP_REVERSAL_NOT_ALLOWED", () -> service.requestReversal(actor, 1, 9, key,
                new ScrapReviewService.ReversalRequest(7L, 11L, 1L, "reason")));
        request("STANDALONE", "PENDING_ADMIN_DECISION", 5L, "{}");
        when(loans.hasOpenBorrowing(2)).thenReturn(true);
        Object result = service.cancel(actor, 1, 9, key, new ScrapReviewService.Cancellation(7L, 10L, "reason"));
        assertThat(result).extracting("status").isEqualTo("RESTORE_REQUIRED");
    }

    @Test
    void storageOutageAndUnknownHistoricalSourceFailClosed() {
        var providers = new StaticListableBeanFactory();
        var offline = new ScrapReviewService(db, reviews, followUps, json, clock, actors, assets, loans, losses,
                repairs, null, providers.getBeanProvider(AttachmentEvidencePort.class));
        reject("SCRAP_ATTACHMENT_STORAGE_UNAVAILABLE", () -> ReflectionTestUtils.invokeMethod(
                offline, "requireDispositionEvidence", null, 1L, current));
        var row = request("HISTORICAL", "PENDING_ADMIN_DECISION", 5L, "{}");
        var decision = new ScrapReviewService.Decision(7L, 10L, "REJECT", "退回", null);
        Object result = ReflectionTestUtils.invokeMethod(service, "rejectAndRestore", actor, current,
                row, decision, json.createObjectNode(), NOW);
        assertThat(result).extracting("status").isEqualTo("RESTORE_REQUIRED");
        verifyNoInteractions(assets);
    }

    @Test
    void factoryApprovalRequiresMatchingInheritedEvidence() {
        var row = request("FACTORY_REPLACEMENT", "PENDING_ADMIN_DECISION", 5L, "{}");
        var input = new ScrapReviewService.Decision(7L, 10L, "APPROVE", "审核", "回收");
        var source = json.createObjectNode();
        source.putObject("repairEvidence").put("repairVersion", 3);
        when(repairs.canRestoreFromScrap(4, 3, 2, 7, 5, null)).thenReturn(true);
        var proof = new ScrapReviewRepository.InitialFactoryProof(1, 1, "厂家", EXECUTED, "销毁", NOW);
        when(reviews.lockInitialFactoryProof(row)).thenReturn(null, proof);
        for (int i = 0; i < 2; i++) {
            reject("SCRAP_DISPOSITION_OUTSIDE_APPROVAL", () -> ReflectionTestUtils.invokeMethod(service,
                    "verifyInheritedProcessor", true, true, source, row, input, true, null));
        }
    }

    @Test
    void onlyExecutedPhysicalRequestAtCurrentVersionCanReverse() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var input = new ScrapReviewService.ReversalRequest(7L, 11L, 1L, "reason");
        for (String status : List.of("PROCESSING", "EXECUTED")) {
            request("STANDALONE", status, 5L, "{}");
            reject("SCRAP_REVERSAL_NOT_ALLOWED", () -> service.requestReversal(actor, 1, 8, key, input));
        }
    }

    @Test
    void recoveryTargetsRequireWrittenOffDispositionAndNoExistingRecovery() {
        var repository = mock(ScrapReadRepository.class);
        var reader = new ScrapReadService(repository, json, actors, assets, clock);
        var row = mock(ScrapReadRows.RequestRow.class);
        when(row.requestStatus()).thenReturn("EXECUTED");
        when(row.sourceType()).thenReturn("LOSS");
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(repository.writtenOffDisposition(row.id())).thenReturn(true);
        for (String kind : List.of("bin", "employee", "location", "unknown")) {
            Boolean allowed = ReflectionTestUtils.invokeMethod(reader, "mayChooseRecoveryTarget", kind, current, row);
            assertThat(allowed).isEqualTo(!"unknown".equals(kind));
        }
        var disposition = new ScrapReadRows.DispositionRow("LOSS_WRITTEN_OFF", null, 0, "{}", "{}", 5);
        var details = new ScrapReadRows.Details(null, disposition, null, null, null);
        assertThat(new ScrapActionPolicy(current, row, details).actions().initiateRecovery()).isTrue();
        when(current.has(Role.ASSET_ADMIN)).thenReturn(false);
        when(row.creatorAccountId()).thenReturn(9L);
        assertThat(new ScrapActionPolicy(current, row, details).actions().initiateRecovery()).isFalse();
    }

    @Test
    void correctionIsLimitedToStandaloneRequestsWithoutExistingCorrection() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var row = mock(ScrapReadRows.RequestRow.class);
        when(row.requestStatus()).thenReturn("RESTORE_REQUIRED");
        when(row.sourceType()).thenReturn("STANDALONE");
        var empty = new ScrapReadRows.Details(null, null, null, null, null);
        assertThat(new ScrapActionPolicy(current, row, empty).actions().initiateCorrection()).isTrue();
        var existing = new ScrapReadRows.Details(null, null, mock(ScrapReadRows.CorrectionRow.class), null, null);
        assertThat(new ScrapActionPolicy(current, row, existing).actions().initiateCorrection()).isFalse();
        when(row.sourceType()).thenReturn("REPAIR");
        assertThat(new ScrapActionPolicy(current, row, empty).actions().initiateCorrection()).isFalse();
    }
}
