package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetReturnPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.business.ReturnLossOpeningPort;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ReturnWorkflowGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetReturnRepository repository = mock(AssetReturnRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final ReturnLossOpeningPort losses = mock(ReturnLossOpeningPort.class);
    private final AssetReturnPort assets = mock(AssetReturnPort.class);
    private AssetReturnService service;

    @BeforeEach
    void authenticated() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("losses", losses);
        service = new AssetReturnService(db, repository, new ObjectMapper(), Clock.systemUTC(),
                actors, assets, null, null, beans.getBeanProvider(ReturnLossOpeningPort.class));
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.id()).thenReturn(2L);
        when(current.employeeId()).thenReturn(3L);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
    }

    @ParameterizedTest
    @CsvSource({",IN_USE,NORMAL,ACTIVE", "4,IN_STOCK,NORMAL,ACTIVE", "4,IN_USE,LOST,ACTIVE",
            "4,IN_USE,NORMAL,DRAFT", "4,BORROWED,NORMAL,ACTIVE"})
    void noReturnCreatedForUnavailableCardOrBrokenBorrowing(Long organization, String lifecycle,
            String exception, String stage) {
        when(repository.lockAsset(1)).thenReturn(new AssetReturnRepository.AssetState(organization, "PERSONAL", 3L,
                null, lifecycle, exception, stage, 1L, 0, "A"));
        var input = new AssetReturnController.Proposal(1L, 0, "归还");
        String code = "BORROWED".equals(lifecycle) ? "RETURN_LOAN_CHANGED" : "RETURN_NOT_AVAILABLE";
        assertThatThrownBy(() -> service.propose(actor, "key", input)).isInstanceOf(LoanFailure.class).hasMessage(code);
        verify(db, never()).update(startsWith("INSERT"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"OPEN,MISSING,2,PENDING,0,RETURN_MISSING_STATE_CHANGED",
            "TRANSFERRED,NORMAL,2,PENDING,0,RETURN_MISSING_STATE_CHANGED",
            "TRANSFERRED,MISSING,9,PENDING,0,RETURN_NOT_PROCESSOR",
            "TRANSFERRED,MISSING,2,CLOSED,0,RETURN_MISSING_STATE_CHANGED",
            "TRANSFERRED,MISSING,2,PENDING,1,RETURN_LOCK_CHANGED"})
    void retryRevalidatesReturnFollowUpOwnerAndLock(String status, String result, long processor,
            String state, long lock, String expected) {
        setupMissing(status, result, processor, state, lock);
        assertThatThrownBy(this::retry).isInstanceOf(LoanFailure.class).hasMessage(expected);
        verify(losses, never()).open(any(), any());
    }

    @Test
    void legacySearchingAssetIsPreparedOnlyWhenNoEarlierReportExists() {
        setupMissing("TRANSFERRED", "MISSING", 2, "PENDING", 0);
        when(losses.open(eq(actor), any())).thenThrow(new ReturnLossOpeningPort.Failure("LOSS_CHANGED", 409));
        when(losses.latest(4L)).thenReturn(new ReturnLossOpeningPort.Summary("5", "SEARCHING", false, null));
        assertThatThrownBy(this::retry).hasMessage("LOSS_CHANGED");
        verify(assets, never()).prepareLegacyMissingReturn(eq(1L), eq(0L), eq(3L), eq(2L), any());
        when(losses.latest(4L)).thenReturn(null);
        assertThatThrownBy(this::retry).hasMessage("LOSS_CHANGED");
        verify(assets).prepareLegacyMissingReturn(eq(1L), eq(0L), eq(3L), eq(2L), any());
    }

    private void retry() {
        var facts = new AssetReturnController.MissingLoss(Instant.EPOCH, "办公室", "已核实最后位置与遗失情况");
        service.retryMissingLoss(actor, 3, 0, "key", new AssetReturnController.MissingRetry(0, 0, facts));
    }

    private void setupMissing(String status, String result, long processor, String state, long lock) {
        var row = mock(AssetReturnRepository.ReturnRow.class);
        when(row.returnStatus()).thenReturn(status);
        when(row.inspectionResult()).thenReturn(result);
        when(row.assetId()).thenReturn(1L);
        when(repository.lockReturn(3)).thenReturn(row);
        when(repository.lockMissingFollowup(3)).thenReturn(new AssetReturnRepository.FollowupRow(
                4, 3, 1, null, "LOST_REPORT", state, processor, "遗失", null, 0, null, null, null));
        when(repository.lockAsset(1)).thenReturn(new AssetReturnRepository.AssetState(4L, "PERSONAL", 3L,
                null, "BORROWED", "SEARCHING", "ACTIVE", 1L, 0, "A"));
        when(repository.lockVersion(1, "RETURN_LOST_REPORT", 4)).thenReturn(lock);
    }

    @Test
    void lostLockPreventsReopeningOrClosingFollowup() {
        setupMissing("TRANSFERRED", "MISSING", 2, "PENDING", 0);
        when(repository.lockAsset(1)).thenReturn(new AssetReturnRepository.AssetState(4L, "PERSONAL", 3L,
                null, "BORROWED", "NORMAL", "ACTIVE", 1L, 0, "A"));
        assertThatThrownBy(this::retry).hasMessage("RETURN_LOCK_CHANGED");
        verify(losses, never()).latest(4L);
        assertThatThrownBy(() -> service.restoreMissing(4, 1, 5)).hasMessage("RETURN_LOCK_CHANGED");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "release", 3L, "CLOSE"))
                .hasMessage("RETURN_LOCK_CHANGED");
        var row = repository.lockReturn(3);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "requireRetainedLock", row))
                .hasMessage("RETURN_LOCK_CHANGED");
    }

    @Test
    void shortMissingReasonCannotOpenReport() {
        var facts = new AssetReturnController.MissingLoss(Instant.EPOCH, "办公室", " 短说明 ");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "openMissing", actor, current,
                3L, 4L, 1L, 0L, "RETURN_LOST_REPORT", 4L, 0L, facts))
                .hasMessage("RETURN_MISSING_LOSS_FACTS_REQUIRED");
        verifyNoInteractions(losses);
    }

    @ParameterizedTest
    @CsvSource({"NORMAL,IN_STOCK", "LOST,IN_USE"})
    void currentCardMustRemainInUseWithoutException(String exception, String lifecycle) {
        var row = mock(AssetReturnRepository.ReturnRow.class);
        when(row.assetId()).thenReturn(1L);
        when(repository.lockAsset(1)).thenReturn(new AssetReturnRepository.AssetState(4L, "PERSONAL", 3L,
                null, lifecycle, exception, "ACTIVE", 1L, 0, "A"));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "currentAsset", row))
                .hasMessage("RETURN_ASSET_CHANGED");
    }

    @Test
    void unknownCatalogMissingCardAndInvalidInspectionAreRejected() {
        var reads = new AssetReturnRepository(db);
        assertThatThrownBy(() -> reads.catalog("other", 1, 0)).hasMessage("RETURN_CATALOG_NOT_FOUND");
        assertThatThrownBy(() -> reads.lockReturn(3)).hasMessage("RETURN_NOT_FOUND");
        var input = mock(AssetReturnController.Inspection.class);
        when(input.result()).thenReturn("OTHER");
        var row = mock(AssetReturnRepository.ReturnRow.class);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "requireInspectionVersion", input, row))
                .hasMessage("RETURN_INSPECTION_INVALID");
    }

    @Test
    void retryResubmissionAndClaimReturnOriginalReceipts() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var facts = new AssetReturnController.MissingLoss(Instant.EPOCH, "办公室", "已核实最后位置与遗失情况");
        var retry = new AssetReturnController.MissingRetry(0, 0, facts);
        for (var entry : Map.of("resubmit-loss", "reason", "claim", Map.of(), "missing-loss", retry).entrySet()) {
            String hash = ReflectionTestUtils.invokeMethod(service, "digest", entry.getKey() + ":3:0", entry.getValue());
            var receipt = new AssetReturnRepository.Receipt(hash,
                    "{\"id\":\"3\",\"assetVersion\":1,\"version\":4,\"ownershipVersion\":2}");
            when(repository.lockReceipt(eq(2L), eq("return:" + entry.getKey()), eq("key"), any())).thenReturn(receipt);
        }
        assertThat(service.resubmitLossRecovery(actor, 3, 0, "key", "reason").version()).isEqualTo(4);
        assertThat(service.claim(actor, 3, 0, "key").version()).isEqualTo(4);
        assertThat(service.retryMissingLoss(actor, 3, 0, "key", retry).version()).isEqualTo(4);
        verifyNoInteractions(db, losses, assets);
    }

    @Test
    void regularReturnCannotUseLossResubmissionOrAnotherDepartmentsVisibility() {
        var row = mock(AssetReturnRepository.ReturnRow.class);
        when(repository.lockReturn(3)).thenReturn(row);
        when(row.parameterSnapshotJson()).thenReturn("{}");
        when(row.returnStatus()).thenReturn("REJECTED");
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        assertThatThrownBy(() -> service.resubmitLossRecovery(actor, 3, 0, "key", "reason"))
                .hasMessage("RETURN_LOSS_SOURCE_REQUIRED");
        when(current.has(Role.ASSET_ADMIN)).thenReturn(false);
        when(current.has(Role.DEPARTMENT_ASSET_MANAGER)).thenReturn(true);
        when(row.usingOrganizationId()).thenReturn(9L);
        when(current.organizationId()).thenReturn(8L);
        assertThatThrownBy(() -> service.get(actor, 3)).hasMessage("RETURN_NOT_FOUND");
        when(current.organizationId()).thenReturn(9L);
        when(row.returnStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(row.processorAccountId()).thenReturn(7L, 2L);
        when(repository.returnLockVersion(0, 3)).thenReturn(1L);
        assertThat(service.get(actor, 3).canReportMissing()).isFalse();
        when(row.processorAccountId()).thenReturn(2L);
        assertThat(service.get(actor, 3).canReportMissing()).isTrue();
    }

    @Test
    void warehouseAndBinMustMatchAndOrdinaryOperatorCannotReturnOthersCard() {
        when(repository.lockWarehouse(1)).thenReturn(new AssetReturnRepository.WarehouseTarget("ACTIVE", 0));
        var input = new AssetReturnController.Inspection("NORMAL", "A", "接收", 1L, 0L, 2L, 0L, 0, 0, null);
        for (Long warehouse : new Long[] {null, 3L}) {
            when(repository.lockLocation(2)).thenReturn(new AssetReturnRepository.LocationTarget("ACTIVE", warehouse, "BIN", 0));
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "target", input))
                    .hasMessage("RETURN_TARGET_INVALID");
        }
        when(repository.lockAsset(1)).thenReturn(new AssetReturnRepository.AssetState(4L, "PERSONAL", 8L,
                null, "IN_USE", "NORMAL", "ACTIVE", 1L, 0, "A"));
        var proposal = new AssetReturnController.Proposal(1L, 0, "归还");
        assertThatThrownBy(() -> service.propose(actor, "key", proposal)).hasMessage("RETURN_FORBIDDEN");
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(repository.lockAsset(1)).thenReturn(new AssetReturnRepository.AssetState(4L, "PERSONAL", 8L,
                null, "IN_USE", "LOST", "ACTIVE", 1L, 0, "A"));
        assertThatThrownBy(() -> service.propose(actor, "other", proposal)).hasMessage("RETURN_NOT_AVAILABLE");
    }

    @Test
    void successfulLockRestorationReopensPendingFollowup() {
        when(db.update(contains("SET business_type='RETURN_LOST_REPORT'"), any(Object[].class))).thenReturn(1);
        service.restoreMissing(4, 1, 5);
        verify(db).update(contains("SET followup_status='PENDING'"), eq(4L));
        verify(db).update(contains("INSERT INTO fams_todo"), any(Object[].class));
    }

    @Test
    void ordinaryEmployeeCannotViewAnotherCustodiansReturn() {
        var row = mock(AssetReturnRepository.ReturnRow.class);
        when(row.responsibleEmployeeId()).thenReturn(9L);
        when(repository.lockReturn(3)).thenReturn(row);
        assertThatThrownBy(() -> service.get(actor, 3)).hasMessage("RETURN_NOT_FOUND");
        verify(repository, never()).followups(3);
    }
}
