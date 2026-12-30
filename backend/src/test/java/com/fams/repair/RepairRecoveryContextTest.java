package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetRepairPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.loan.LoanRepairPort;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class RepairRecoveryContextTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RepairReadRepository reads = mock(RepairReadRepository.class);
    private final RepairReadRows.Header header = mock(RepairReadRows.Header.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final LoanRepairPort loans = mock(LoanRepairPort.class);
    private final RepairFactoryService factory = mock(RepairFactoryService.class);
    private final RepairService service = new RepairService(db, reads, null, new ObjectMapper(),
            Clock.systemUTC(), actors, mock(AssetRepairPort.class), loans, null, null, null,
            mock(RepairFactoryGuard.class), factory);

    @BeforeEach
    void processing() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(reads.lockedHeader(1)).thenReturn(header);
        when(header.id()).thenReturn(1L);
        when(header.assetId()).thenReturn(2L);
        when(header.processorAccountId()).thenReturn(3L);
        when(header.repairStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(reads.lockedActiveVersions(2, 1)).thenReturn(List.of(1L));
    }

    @ParameterizedTest
    @CsvSource({"CLOSED,2,3", "WAREHOUSE_PROCESSING,9,3", "WAREHOUSE_PROCESSING,2,9"})
    void lossRecoveryCannotReviveAnotherRepair(String status, long asset, long processor) {
        when(header.repairStatus()).thenReturn(status);
        assertThatThrownBy(() -> service.resumeFromLoss(actor, current, 1, asset, processor, 4, 5, 6L))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_LOSS_SOURCE_CHANGED");
    }

    @Test
    void recoveryWithoutBorrowingDoesNotInventLoanVersion() {
        assertThatThrownBy(() -> service.resumeFromLoss(actor, current, 1, 2, 3, 4, 5, null))
                .hasMessage("REPAIR_LOCK_CHANGED");
        verify(loans).requireIdentity(2, null, null);
    }

    @Test
    void restorationRequiresCurrentVersionAndUnchangedLoan() {
        assertThat(service.canRestoreFromScrap(1, 1, 2, 0, 3, null)).isFalse();
        when(db.queryForList(contains("fams_system_account"), eq(Long.class), eq(3L))).thenReturn(List.of(3L));
        var loan = new LoanRepairPort.Context(4, 5, 6, 7, LocalDate.EPOCH);
        when(loans.open(2)).thenReturn(loan);
        assertThat(service.canRestoreFromScrap(1, 0, 2, 0, 3, null)).isFalse();
        assertThat(service.canRestoreFromScrap(1, 0, 2, 0, 3, loan)).isTrue();
    }

    @Test
    void lostLockPreventsEitherHandoffFromAdvancingRepair() {
        var source = new RepairService.LossSource(1, 2, 0, 3, java.time.Instant.EPOCH, "{}");
        assertThatThrownBy(() -> service.handoffToLoss(actor, current, source, 4, 1))
                .hasMessage("REPAIR_LOCK_CHANGED");
        assertThatThrownBy(() -> service.restoreFromScrap(actor, current, 1, 0, 2, 4, 1, 5, 3, false))
                .hasMessage("REPAIR_SCRAP_LOCK_CHANGED");
        verify(db, never()).update(startsWith("UPDATE fams_repair_request"), any(Object[].class));
    }

    @Test
    void closingRepairRequiresMatchingHandoffAndLoan() {
        when(current.id()).thenReturn(3L);
        assertThatThrownBy(() -> service.closeFromScrap(actor, current, 1, 1, 2, 0, 4, null))
                .hasMessage("REPAIR_SCRAP_SOURCE_CHANGED");
        when(loans.open(2)).thenReturn(new LoanRepairPort.Context(4, 5, 6, 7, LocalDate.EPOCH));
        assertThatThrownBy(() -> service.closeFromScrap(actor, current, 1, 0, 2, 0, 4, null))
                .hasMessage("REPAIR_SCRAP_SOURCE_CHANGED");
        verify(db, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void factoryLossCloseRechecksProcessorAndCurrentSource() {
        var source = new RepairService.FactoryLossScrap(1, 0, 7, 1, 3, null);
        when(current.id()).thenReturn(9L, 3L);
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> service.closeFromFactoryLossScrap(actor, current, source, 0, 4))
                    .hasMessage("REPAIR_SCRAP_SOURCE_CHANGED");
        }
        verify(db, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void factoryEvidenceMustExistAndStillMatchReplacement() {
        var evidence = mock(RepairFactoryService.ScrapEvidence.class);
        when(evidence.roundId()).thenReturn(7L);
        when(evidence.replacementId()).thenReturn(8L);
        when(factory.replacementScrapEvidence(1, 7, 8, 2)).thenReturn(null, evidence);
        assertThat(service.matchesFactoryScrapEvidence(1, 2, null)).isFalse();
        assertThat(service.matchesFactoryScrapEvidence(1, 2, evidence)).isFalse();
        assertThat(service.matchesFactoryScrapEvidence(1, 2, evidence)).isTrue();
    }

    @Test
    void failedLockTransferDoesNotAdvanceRepair() {
        var loan = new LoanRepairPort.Context(4, 5, 6, 7, LocalDate.EPOCH);
        when(loans.open(2)).thenReturn(loan);
        assertThatThrownBy(() -> service.resumeFromLoss(actor, current, 1, 2, 3, 4, 5, 6L))
                .hasMessage("REPAIR_LOCK_CHANGED");
        verify(loans).requireIdentity(2, null, 5L);
        verify(db, never()).update(startsWith("UPDATE fams_repair_request"), any(Object[].class));
    }

    @Test
    void targetChangeRequiresProcessingAndPhysicalAcceptance() {
        when(header.repairStatus()).thenReturn("CLOSED");
        reject();
        when(header.repairStatus()).thenReturn("WAREHOUSE_PROCESSING");
        reject();
    }

    private void reject() {
        assertThatThrownBy(() -> service.targetChangeContext(actor, 1, 2))
                .hasMessage("REPAIR_PHYSICAL_ACCEPTANCE_REQUIRED");
    }

    @Test
    void latestApprovalSupersedesOriginalDepartmentCustodian() {
        when(db.queryForList(contains("fams_repair_physical_handling"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(1L));
        when(header.sourceSnapshotJson()).thenReturn("""
                {"lifecycle":"IN_USE","assetCode":"A01","custodyType":"SHARED","usingOrganizationId":"4",
                 "departmentResponsibleEmployeeId":"5","locationId":"6"}
                """);
        var original = service.targetChangeContext(actor, 1, 2);
        assertThat(original.target()).containsEntry("employeeId", "5");
        assertThat(original.approvedTargetId()).isNull();
        var approved = mock(RepairReadRows.Target.class);
        when(approved.id()).thenReturn(7L);
        when(approved.targetJson()).thenReturn("{\"employeeId\":\"8\"}");
        when(reads.latestApprovedTarget(1)).thenReturn(approved);
        var latest = service.targetChangeContext(actor, 1, 2);
        assertThat(latest.approvedTargetId()).isEqualTo("7");
        assertThat(latest.target()).containsOnlyKeys("employeeId").containsEntry("employeeId", "8");
    }
}
