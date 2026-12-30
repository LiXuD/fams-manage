package com.fams.loss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetLossPort.RecoveryView;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.loss.LossReadRepository.Report;
import java.time.LocalDateTime;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;

class LinkedProcessorPolicyTest {
    private static final Current OPERATOR = new Current(7, "warehouse", 10, 3, Set.of(Role.WAREHOUSE_OPERATOR));
    private final Report report = mock(Report.class);
    private final RecoveryView asset = mock(RecoveryView.class);
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({"7,7,7,true", "8,7,7,false", "7,8,7,false", "7,7,8,false", ",,7,true", ",,,true"})
    void claimRequiresEveryLinkedProcessorToMatch(Long factory, Long returns, Long internal, boolean claim) {
        when(report.reportStatus()).thenReturn("WAITING_WAREHOUSE_CLAIM");
        var policy = new LossReportPolicy(factory, returns, internal);
        assertThat(policy.actions(OPERATOR, report, null, json.createObjectNode(), false, false).claim())
                .isEqualTo(claim);
    }

    @Test
    void searchDoesNotGrantConfirmationToOtherOperatorsOrAdministrators() {
        when(report.reportStatus()).thenReturn("SEARCHING");
        when(report.processorAccountId()).thenReturn(8L);
        var policy = new LossReportPolicy(8L, null, null);
        var admin = new Current(8, "admin", 11, 3, Set.of(Role.ASSET_ADMIN));
        for (var viewer : java.util.List.of(OPERATOR, admin)) {
            var actions = policy.actions(viewer, report, null, json.createObjectNode(), false, false);
            assertThat(actions.confirmLost()).isFalse();
            assertThat(actions.recoverOriginal()).isFalse();
            assertThat(actions.recoverFactory()).isFalse();
        }
    }

    @Test
    void authorizedProcessorStillNeedsConfirmationSnapshotToRequestScrap() {
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        when(report.processorAccountId()).thenReturn(7L);
        when(report.confirmedLostAt()).thenReturn(LocalDateTime.of(2026, 1, 1, 0, 0));
        when(asset.lifecycle()).thenReturn("IN_STOCK");
        when(asset.exceptionStatus()).thenReturn("LOST");
        when(asset.eligible()).thenReturn(true);
        var original = json.createObjectNode().put("lifecycle", "IN_STOCK");
        var policy = new LossReportPolicy(null, null, null);
        assertThat(policy.actions(OPERATOR, report, asset, original, false, false).requestScrap()).isFalse();
    }

    @Test
    void internalRepairRoutesSearchToAssignedTechnicianOnly() {
        when(report.reportStatus()).thenReturn("SEARCHING");
        when(report.processorAccountId()).thenReturn(7L);
        var owner = new LossReportPolicy(null, null, 7L);
        var actions = owner.actions(OPERATOR, report, null, json.createObjectNode(), false, false);
        assertThat(actions.recoverInternalRepair()).isTrue();
        assertThat(actions.recoverOriginal()).isFalse();
        var other = new LossReportPolicy(null, null, 8L);
        assertThat(other.actions(OPERATOR, report, null, json.createObjectNode(), false, false)
                .recoverInternalRepair()).isFalse();
    }

    @Test
    void confirmedRecoveryRequiresCurrentAssetAndUnrecoveredReport() {
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        when(report.processorAccountId()).thenReturn(7L);
        var policy = new LossReportPolicy(null, null, 7L);
        var original = json.createObjectNode().put("lifecycle", "UNDER_REPAIR");
        assertThat(policy.actions(OPERATOR, report, null, original, false, true).followUp()).isFalse();
        when(asset.lifecycle()).thenReturn("UNDER_REPAIR");
        assertThat(policy.actions(OPERATOR, report, asset, original, false, true).requestInternalRepairRecovery())
                .isTrue();
        when(asset.lifecycle()).thenReturn("PENDING_SCRAP");
        var pending = policy.actions(OPERATOR, report, asset, original, false, true);
        assertThat(pending.followUp()).isFalse();
        assertThat(pending.requestInternalRepairRecovery()).isFalse();
        when(report.recoveredAt()).thenReturn(LocalDateTime.of(2026, 1, 1, 0, 0));
        when(asset.lifecycle()).thenReturn("UNDER_REPAIR");
        assertThat(policy.actions(OPERATOR, report, asset, original, false, true).requestInternalRepairRecovery())
                .isFalse();
    }

    @Test
    void scrapRequiresUnlockedAssetAndAuthorizedActor() {
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        when(report.confirmationSnapshotJson()).thenReturn("{}");
        when(report.confirmedLostAt()).thenReturn(LocalDateTime.of(2026, 1, 1, 0, 0));
        when(asset.lifecycle()).thenReturn("IN_USE");
        when(asset.exceptionStatus()).thenReturn("LOST");
        when(asset.eligible()).thenReturn(true);
        var original = json.createObjectNode().put("lifecycle", "IN_USE");
        var policy = new LossReportPolicy(null, null, null);
        assertThat(policy.actions(OPERATOR, report, asset, original, false, false).requestScrap()).isFalse();
        when(report.processorAccountId()).thenReturn(7L);
        assertThat(policy.actions(OPERATOR, report, asset, original, false, false).requestScrap()).isTrue();
        when(asset.locked()).thenReturn(true);
        assertThat(policy.actions(OPERATOR, report, asset, original, false, false).requestScrap()).isFalse();
    }
}
