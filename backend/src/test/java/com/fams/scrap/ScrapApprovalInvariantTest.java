package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.Role;
import com.fams.loan.LoanLossPort;
import com.fams.loss.LossScrapSourcePort;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class ScrapApprovalInvariantTest extends ScrapReviewFixture {
    private static final String FACTORY = """
            {"lifecycle_status":"FACTORY_REPAIR","lossEvidence":{"factoryRepair":{
            "repairId":5,"repairVersion":1,"roundId":6,"roundVersion":1,"processorAccountId":7}}}
            """;

    @Test
    void rejectedLossCannotRestoreChangedLoanOrFactoryContext() {
        assertThat(restorable("{\"lifecycle_status\":\"FACTORY_REPAIR\"}")).isFalse();
        assertThat(restorable(FACTORY)).isFalse();
        String borrowed = """
                {"lifecycle_status":"BORROWED","responsible_employee_id":3,"using_organization_id":4,
                 "lossEvidence":{"loanId":"5","loanVersion":6}}
                """;
        assertThat(restorable(borrowed)).isFalse();
        when(loans.openBorrowing(2, 3, 4)).thenReturn(Optional.of(new LoanLossPort.OpenBorrowing(9, 6)))
                .thenReturn(Optional.of(new LoanLossPort.OpenBorrowing(5, 9)));
        assertThat(restorable(borrowed)).isFalse();
        assertThat(restorable(borrowed)).isFalse();
        when(loans.hasOpenBorrowing(2)).thenReturn(true);
        assertThat(restorable("{\"lifecycle_status\":\"IN_USE\"}")).isFalse();
        verifyNoInteractions(assets);
    }

    private boolean restorable(String snapshot) {
        return Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(service, "restoreLoss",
                2L, 7L, 1L, json.readTree(snapshot), 5L, NOW));
    }

    @Test
    void inheritedProcessorAndRepairVersionAreRequiredBeforeApproval() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        request("REPAIR", "PENDING_ADMIN_DECISION", null, "{}");
        rejectApproval(METHOD);
        request("REPAIR", "PENDING_ADMIN_DECISION", 5L, "{}");
        rejectApproval(METHOD);
        request("LOSS", "PENDING_ADMIN_DECISION", 5L, FACTORY);
        rejectApproval("LOSS_WRITTEN_OFF");
        request("LOSS", "PENDING_ADMIN_DECISION", 7L, FACTORY);
        rejectApproval("LOSS_WRITTEN_OFF");
    }

    private void rejectApproval(String method) {
        var decision = new ScrapReviewService.Decision(7L, 10L, "APPROVE", "批准", method);
        reject("SCRAP_SOURCE_OR_OWNERSHIP_CHANGED", () -> service.decide(actor, 1, 9, key, decision));
    }

    @Test
    void lossExecutionCannotUsePhysicalApprovalOrStaleFacts() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        request("REPAIR", "PROCESSING", 5L, "{}");
        reject("SCRAP_SOURCE_OR_OWNERSHIP_CHANGED", () -> execute(7, 8, "0123456789"));
        request("LOSS", "PROCESSING", 5L, "{}");
        reject("SCRAP_REQUEST_CHANGED", () -> execute(6, 8, "0123456789"));
        reject("SCRAP_SOURCE_OR_OWNERSHIP_CHANGED", () -> execute(7, 9, "0123456789"));
        reject("SCRAP_LOSS_EVIDENCE_REQUIRED", () -> execute(7, 8, " 短 "));
        var stale = mock(ScrapReviewRepository.Request.class);
        when(stale.processorAccountId()).thenReturn(5L);
        when(stale.requestStatus()).thenReturn("PROCESSING");
        when(stale.version()).thenReturn(9L);
        when(stale.assetVersion()).thenReturn(7L);
        when(stale.ownershipVersion()).thenReturn(8L);
        when(stale.sourceType()).thenReturn("LOSS");
        when(stale.decisionSnapshotJson()).thenReturn("{\"decision\":{\"approvedDisposition\":\"其他\"}}");
        when(reviews.lockRequest(1)).thenReturn(stale);
        reject("SCRAP_DISPOSITION_OUTSIDE_APPROVAL", () -> execute(7, 8, "0123456789"));
        verifyNoInteractions(losses, assets);
    }

    @ParameterizedTest
    @CsvSource({"9,IN_USE,true,{}", "2,IN_STOCK,true,{}", "2,IN_USE,false,{}", "2,IN_USE,true,[]"})
    void lossEvidenceMustIdentifyOriginalAssetCustodyAndConfirmation(long asset, String state,
            boolean unchanged, String confirmation) {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        request("LOSS", "PROCESSING", 5L,
                "{\"lifecycle_status\":\"IN_USE\",\"lossEvidence\":{\"reportVersion\":1,\"confirmation\":{}}}");
        when(losses.requireExecutionEvidence(4, 1)).thenReturn(
                new LossScrapSourcePort.ConfirmedLoss(asset, state, "{}", EXECUTED, confirmation, null));
        when(assets.matchesOriginalLossCustody(any(), any())).thenReturn(unchanged);
        reject("SCRAP_LOSS_SOURCE_CHANGED", () -> execute(7, 8, "0123456789"));
        verifyNoInteractions(db, repairs);
    }

    private void execute(long version, long ownership, String proof) {
        var input = new ScrapReviewService.LossExecution(version, 10L, ownership, proof);
        service.executeLoss(actor, 1, 9, key, input);
    }

    @ParameterizedTest
    @CsvSource({"OPEN,REPAIR,9,8,回收", "EXECUTED,LOSS,9,8,回收", "EXECUTED,REPAIR,8,8,回收",
            "EXECUTED,REPAIR,9,7,回收", "EXECUTED,REPAIR,9,8,其他"})
    void dispositionMustMatchExecutedStateVersionsAndMethod(String state, String type, long version,
            long ownership, String method) {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        request(type, state, 5L, "{}");
        when(reviews.lockDisposition(1)).thenReturn(new ScrapReviewRepository.Disposition(5, "PENDING_DISPOSITION", 1));
        var input = new ScrapReviewService.DispositionCompletion(version, ownership, "A", null, NOW, method,
                "接收方", 3L, 1L, List.of(key));
        String code = METHOD.equals(method) ? "SCRAP_DISPOSITION_CHANGED" : "SCRAP_DISPOSITION_OUTSIDE_APPROVAL";
        reject(code, () -> service.completeDisposition(actor, 1, 1, key, input));
        verifyNoInteractions(db, assets);
    }
}
