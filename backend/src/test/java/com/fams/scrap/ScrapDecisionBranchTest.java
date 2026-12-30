package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.Role;
import com.fams.loss.LossScrapSourcePort;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ScrapDecisionBranchTest extends ScrapReviewFixture {
    @ParameterizedTest
    @CsvSource({"ASSET_ADMIN,5", "WAREHOUSE_OPERATOR,6"})
    void visibilityAloneDoesNotGrantProcessorCatalog(String role, long processor) {
        when(current.has(Role.valueOf(role))).thenReturn(true);
        var repository = mock(ScrapReadRepository.class);
        var row = mock(ScrapReadRows.RequestRow.class);
        when(row.requestStatus()).thenReturn("PROCESSING");
        when(row.processorAccountId()).thenReturn(processor);
        when(repository.visible(any(), eq(1L))).thenReturn(row);
        var read = new ScrapReadService(repository, json, actors, assets, clock);
        reject("SCRAP_PROCESSOR_REQUIRED", () -> read.catalog(actor, 1, "employee", 1, 10));
        verify(repository, never()).choices(anyString(), anyInt(), anyInt());
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYEE", "DEPARTMENT_ASSET_MANAGER"})
    void ordinaryRecoveryInitiatorMustBeCreator(String role) {
        when(current.has(Role.valueOf(role))).thenReturn(true);
        request("LOSS", "EXECUTED", 5L, "{}");
        reject("SCRAP_RECOVERY_FORBIDDEN", () -> recover(9));
        verifyNoInteractions(assets);
    }

    @ParameterizedTest
    @CsvSource({"PROCESSING,9,", "EXECUTED,8,", "EXECUTED,9,", "EXECUTED,9,DISPOSED"})
    void recoveryRequiresCurrentExecutedRequestAndLossWriteOff(String status, long version, String disposition) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        request("LOSS", status, 5L, "{}");
        if (disposition != null) {
            when(reviews.lockDispositionCompletion(1)).thenReturn(
                    new ScrapReviewRepository.DispositionCompletion(disposition, "{}"));
        }
        reject("SCRAP_RECOVERY_NOT_ALLOWED", () -> recover(version));
        verifyNoInteractions(assets);
    }

    private void recover(long version) {
        var input = new ScrapReviewService.RecoveryRequest(7L, NOW, 1L, 2L, 3L, 4L, 5L, "已找到");
        service.requestRecovery(actor, 1, version, key, input);
    }

    @Test
    void rejectedRepairWithoutProcessorPreservesLockForManualRestoration() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        request("REPAIR", "PENDING_ADMIN_DECISION", null, "{\"repairEvidence\":{\"repairVersion\":1}}");
        var decision = new ScrapReviewService.Decision(7L, 10L, "REJECT", "来源待核对", null);
        var receipt = service.decide(actor, 1, 9, key, decision);
        assertThat(receipt.status()).isEqualTo("RESTORE_REQUIRED");
        assertThat(receipt.processorAccountId()).isNull();
        assertThat(receipt.assetVersion()).isEqualTo(7);
        verifyNoInteractions(repairs);
        verify(db, never()).update(startsWith("UPDATE fams_asset_business_lock"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"LOSS,8", "STANDALONE,6"})
    void physicalScrapRequiresMatchingSourceAndOwnership(String type, long ownership) {
        processing(type, "{}");
        reject("SCRAP_SOURCE_OR_OWNERSHIP_CHANGED", () -> execute(ownership, METHOD, null));
        verifyNoInteractions(loans);
    }

    @Test
    void physicalScrapChecksApprovalThenCustodianBeforeReadingCalendar() {
        processing("STANDALONE", "{}");
        reject("SCRAP_DISPOSITION_OUTSIDE_APPROVAL", () -> execute(8, "其他", null));
        reject("SCRAP_DISPOSITION_CUSTODIAN_CHANGED", () -> execute(8, METHOD, null));
        verifyNoInteractions(db);
    }

    @Test
    void disposalDefaultsToThirtyLocalDaysAndExpiresAtNextMidnight() {
        processing("STANDALONE", "{}");
        when(reviews.lockActiveCustodian(11, 12)).thenReturn(true);
        when(db.queryForObject(contains("fams_business_parameter_state"), eq(String.class)))
                .thenReturn("{\"timezone\":\"Asia/Shanghai\"}");
        reject("SCRAP_DISPOSITION_DATE_INVALID", () -> execute(8, METHOD, LocalDate.of(2025, 12, 31)));
        allowRelease();
        var receipt = execute(8, METHOD, null);
        assertThat(receipt.status()).isEqualTo("EXECUTED");
        verify(db).update(startsWith("INSERT INTO fams_scrap_disposition"), eq(1L), eq(5L),
                eq(LocalDate.of(2026, 1, 31)), eq(Instant.parse("2026-01-31T16:00:00Z")), eq("Asia/Shanghai"),
                anyString(), eq(NOW), eq(NOW));
    }

    private ScrapReviewService.Receipt execute(long ownership, String method, LocalDate date) {
        var input = new ScrapReviewService.Execution(7L, 10L, ownership, "A01", null, 3L, 4L,
                11L, 12L, NOW, true, "已核对报废实物和处置凭证", method, date);
        return service.execute(actor, 1, 9, key, input);
    }

    @ParameterizedTest
    @CsvSource({"STANDALONE,8", "FACTORY_REPLACEMENT,6"})
    void factoryScrapRequiresMatchingSourceAndOwnership(String type, long ownership) {
        processing(type, "{}");
        reject("SCRAP_SOURCE_OR_OWNERSHIP_CHANGED", () -> executeFactory(ownership));
        verifyNoInteractions(repairs);
    }

    @Test
    void missingFactoryProofOrUnapprovedMethodCannotCompleteDisposition() {
        var row = processing("FACTORY_REPLACEMENT", "{}");
        reject("SCRAP_DISPOSITION_OUTSIDE_APPROVAL", () -> executeFactory(8));
        when(reviews.lockInitialFactoryProof(row)).thenReturn(proof("其他"));
        reject("SCRAP_DISPOSITION_OUTSIDE_APPROVAL", () -> executeFactory(8));
        verifyNoInteractions(db, loans);
    }

    @Test
    void factoryScrapClosesOnlyTheFrozenBorrowing() {
        var row = processing("FACTORY_REPLACEMENT", """
                {"repairEvidence":{"repairVersion":1,"borrowing":{"id":21,"version":3,
                 "borrowerEmployeeId":22,"organizationId":23,"expectedReturnDate":"2026-02-01"}}}
                """);
        when(reviews.lockInitialFactoryProof(row)).thenReturn(proof(METHOD));
        allowRelease();
        assertThat(executeFactory(8).status()).isEqualTo("EXECUTED");
        verify(loans).terminateLost(2, 22, 23, 21, 3, NOW);
    }

    private ScrapReviewRepository.InitialFactoryProof proof(String method) {
        return new ScrapReviewRepository.InitialFactoryProof(4, 1, "厂家", EXECUTED, method, NOW);
    }

    private ScrapReviewService.Receipt executeFactory(long ownership) {
        var input = new ScrapReviewService.FactoryExecution(7L, 10L, ownership, NOW);
        return service.executeFactory(actor, 1, 9, key, input);
    }

    @ParameterizedTest
    @CsvSource({",,", "10,2,5", "1,20,5", "1,2,50"})
    void lossWriteOffRejectsMissingOrChangedFactoryIdentity(Long repair, Long round, Long processor) {
        String factory = repair == null ? "" : """
                ,"factoryRepair":{"repairId":%d,"repairVersion":1,"roundId":%d,"roundVersion":1,
                "processorAccountId":%d,"borrowing":null}
                """.formatted(repair, round, processor);
        processing("LOSS", """
                {"lifecycle_status":"UNDER_REPAIR","lossEvidence":{"reportVersion":1,"confirmation":{}%s}}
                """.formatted(factory));
        var source = new LossScrapSourcePort.FactorySource(1, 2, 5);
        var loss = new LossScrapSourcePort.ConfirmedLoss(2, "UNDER_REPAIR", "{}", EXECUTED, "{}", source);
        when(losses.requireExecutionEvidence(4, 1)).thenReturn(loss);
        when(assets.matchesOriginalLossCustody(any(), any())).thenReturn(true);
        var input = new ScrapReviewService.LossExecution(7L, 10L, 8L, "已核对返厂及遗失确认记录");
        reject("SCRAP_LOSS_SOURCE_CHANGED", () -> service.executeLoss(actor, 1, 9, key, input));
        verifyNoInteractions(repairs, loans, db);
    }

    private ScrapReviewRepository.Request processing(String type, String source) {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        return request(type, "PROCESSING", 5L, source);
    }

    private void allowRelease() {
        when(db.update(startsWith("UPDATE fams_asset_business_lock"), eq(NOW), eq(2L), eq(1L),
                eq(1L), eq(10L))).thenReturn(1);
    }
}
