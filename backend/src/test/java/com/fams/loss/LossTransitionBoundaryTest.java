package com.fams.loss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetLossPort;
import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.business.ReturnLossOpeningPort;
import com.fams.loan.LossReturnPort;
import com.fams.repair.FactoryRepairLossPort;
import com.fams.repair.InternalRepairLossPort;
import com.fams.repair.RepairFactoryService;
import com.fams.repair.RepairService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class LossTransitionBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    private static final LocalDate TODAY = LocalDate.ofInstant(NOW, ZoneOffset.UTC);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final LossReadRepository reads = mock(LossReadRepository.class);
    private final LossReadRepository.Report report = mock(LossReadRepository.Report.class);
    private final AssetLossPort assets = mock(AssetLossPort.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    private final UUID key = UUID.randomUUID();
    private final LossService service = new LossService(db, reads, json, Clock.fixed(NOW, ZoneOffset.UTC), actors,
            assets, null, null, null, null, null, null, null, beans.getBeanProvider(AttachmentEvidencePort.class));

    @BeforeEach
    void frozenReport() {
        role(Role.ASSET_ADMIN);
        when(reads.lockedReport(1)).thenReturn(report);
        when(report.id()).thenReturn(1L);
        when(report.assetId()).thenReturn(2L);
        when(report.creatorAccountId()).thenReturn(3L);
        when(report.processorAccountId()).thenReturn(3L);
        when(report.sourceSnapshotJson()).thenReturn("{}");
        when(report.lastSeenAt()).thenReturn(LocalDateTime.ofInstant(NOW.minusSeconds(60), ZoneOffset.UTC));
        when(reads.lockedBusinessLocks(2, 1)).thenReturn(List.of(new LossReadRepository.BusinessLock(1L, 0)));
    }

    @ParameterizedTest
    @CsvSource({"61,true,现场身份与资产编号已复核,LOSS_RECOVERY_TIME_INVALID",
            "0,false,现场身份与资产编号已复核,LOSS_RECOVERY_EVIDENCE_REQUIRED",
            "0,true,' 123456789 ',LOSS_RECOVERY_EVIDENCE_REQUIRED"})
    void bothRecoveryRoutesCheckEvidenceBeforeAssetMutation(int secondsAgo, boolean verified, String proof,
            String originalError) {
        role(Role.WAREHOUSE_OPERATOR);
        when(report.reportStatus()).thenReturn("SEARCHING");
        var time = NOW.minusSeconds(secondsAgo);
        var original = execution(time, verified, "INTACT", proof);
        reject(originalError, () -> service.recoverSearching(actor, 1, 0, key, original));
        var damaged = new LossInput.RepairRecovery(execution(time, verified, "DAMAGED", proof),
                "现场检查确认屏幕破损无法使用", "HIGH");
        reject("LOSS_RECOVERY_EVIDENCE_REQUIRED", () -> service.recoverToRepair(actor, 1, 0, key, damaged));
        verifyNoInteractions(assets);
    }

    @Test
    void priorConfirmationIsALowerBoundForReportedDiscoveryTime() {
        role(Role.WAREHOUSE_OPERATOR);
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        when(report.confirmedLostAt()).thenReturn(LocalDateTime.ofInstant(NOW.minusSeconds(10), ZoneOffset.UTC));
        var input = execution(NOW.minusSeconds(11), true, "INTACT", "现场身份与资产编号已复核");
        var request = new LossInput.RecoveryRequest(0, input.facts());
        reject("LOSS_RECOVERY_TIME_INVALID", () -> service.requestRecovery(actor, 1, 0, key, request));
        verifyNoInteractions(assets);
    }

    @Test
    void creatorOnlyPhotoUploadDoesNotInheritAdministrativeVisibility() {
        when(report.creatorAccountId()).thenReturn(9L);
        reject("LOSS_CREATOR_REQUIRED", () -> service.photoUploader(actor, 1));
        verifyNoInteractions(assets);
    }

    private LossInput.RecoveryExecution execution(Instant time, boolean verified, String condition, String proof) {
        var facts = new LossInput.RecoveryFacts(time, "A", null, 6, 1, verified, condition, true, proof);
        return new LossInput.RecoveryExecution(0, 0, 0, facts);
    }

    @ParameterizedTest
    @CsvSource({"ASSET_ADMIN,8,8,true,true,false,false", "EMPLOYEE,3,3,false,true,false,false",
            "EMPLOYEE,8,8,false,false,false,false", "WAREHOUSE_OPERATOR,8,3,false,false,true,true",
            "WAREHOUSE_OPERATOR,3,8,false,true,true,false"})
    void reportVisibilityDoesNotImplyAuthorityOverEveryRecovery(Role role, long creator, long processor,
            boolean decide, boolean cancel, boolean claim, boolean execute) {
        role(role);
        when(report.reportStatus()).thenReturn("RECOVERED");
        when(report.recoveredAt()).thenReturn(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        recoveryActions("PENDING_ADMIN_DECISION", creator, null,
                new LossViews.RecoveryActions(decide, cancel, false, false));
        recoveryActions("WAITING_WAREHOUSE_CLAIM", creator, null,
                new LossViews.RecoveryActions(false, false, claim, false));
        recoveryActions("VERIFYING", creator, processor,
                new LossViews.RecoveryActions(false, false, false, execute));
        verifyNoInteractions(assets);
    }

    private void recoveryActions(String status, long creator, Long processor, LossViews.RecoveryActions expected) {
        var attempt = new LossReadRepository.Recovery(8, 0, 1, status, creator, processor, 0, "{}", null, null);
        when(reads.recoveries(1)).thenReturn(List.of(attempt));
        when(reads.recoveriesTotal(1)).thenReturn(1L);
        var detail = service.get(actor, 1);
        assertThat(detail.photosAvailable()).isFalse();
        assertThat(detail.recoveries()).extracting(LossViews.LossRecovery::actions).containsExactly(expected);
    }

    @Test
    void approvalRequiresValidResultAndAtLeastOnePhotoEvenWhenStorageIsOffline() {
        when(report.reportStatus()).thenReturn("PENDING_ADMIN_DECISION");
        reject("LOSS_DECISION_INVALID", () -> decide("OTHER"));
        reject("LOSS_PHOTO_REQUIRED", () -> decide("APPROVE"));
        beans.addBean("photos", mock(AttachmentEvidencePort.class));
        reject("LOSS_PHOTO_REQUIRED", () -> decide("APPROVE"));
        verifyNoInteractions(db);
    }

    @Test
    void searchRejectsStaleOwnershipAndDatesOutsideReviewPeriod() {
        role(Role.WAREHOUSE_OPERATOR);
        when(report.reportStatus()).thenReturn("VERIFYING");
        when(db.queryForObject(contains("fams_business_parameter_state"), eq(String.class)))
                .thenReturn("{\"timezone\":\"UTC\"}");
        reject("LOSS_PROCESSOR_OR_ASSET_CHANGED", () -> search(1, 0, NOW, TODAY));
        reject("LOSS_PROCESSOR_OR_ASSET_CHANGED", () -> search(0, 1, NOW, TODAY));
        reject("LOSS_SEARCH_DATE_INVALID", () -> search(0, 0, NOW.minusSeconds(61), TODAY));
        reject("LOSS_SEARCH_DATE_INVALID", () -> search(0, 0, NOW, TODAY.minusDays(1)));
        verifyNoInteractions(assets);
    }

    @Test
    void originalRecoveryCannotReplaceRetainedRepairOrDuplicateAnExistingRecovery() {
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        role(Role.AUDIT_READ_ONLY);
        reject("LOSS_ROLE_REQUIRED", this::recover);
        role(Role.EMPLOYEE);
        when(report.recoveredAt()).thenReturn(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        reject("LOSS_ALREADY_RECOVERED", this::recover);
        when(report.recoveredAt()).thenReturn(null);
        for (String retained : List.of("factorySource", "internalRepairSource")) {
            var snapshot = json.createObjectNode();
            snapshot.putObject(retained).put("processorAccountId", "3");
            when(report.sourceSnapshotJson()).thenReturn(snapshot.toString());
            reject("LOSS_RECOVERY_PURPOSE_CHANGED", this::recover);
        }
        verifyNoInteractions(assets);
    }

    @Test
    void cancellationRequiresCreatorOrAdminBeforeCheckingCurrentApprovalState() {
        var recovery = mock(LossReadRepository.Recovery.class);
        when(reads.recoveryReportId(5)).thenReturn(1L);
        when(reads.lockedRecovery(5)).thenReturn(recovery);
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        when(recovery.creatorAccountId()).thenReturn(9L);
        when(recovery.recoveryStatus()).thenReturn("CLOSED");
        role(Role.EMPLOYEE);
        reject("LOSS_CREATOR_REQUIRED", this::cancel);
        role(Role.ASSET_ADMIN);
        reject("LOSS_RECOVERY_CHANGED", this::cancel);
        when(recovery.creatorAccountId()).thenReturn(3L);
        when(recovery.recoveryStatus()).thenReturn("PENDING_ADMIN_DECISION");
        reject("LOSS_LOCK_CHANGED", this::cancel);
    }

    @Test
    void replayUsesStoredOutcomeWithoutRepeatingDecisionOrCancellation() {
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        receipt("DECIDE:1", new LossInput.Decision("APPROVE", "审核通过"), LossViews.lossReport(json, report));
        receipt("RECOVERY_CANCEL:5", new LossInput.Reason("撤销申请"),
                LossViews.lossReportWithRecovery(json, report, "5", 2, "CANCELLED"));
        assertThat(decide("APPROVE").id()).isEqualTo("1");
        assertThat(cancel().id()).isEqualTo("1");
        verifyNoInteractions(assets, db);
    }

    private void receipt(String operation, Object input, Object response) {
        String hash = LossPayloads.fingerprint(json, operation, 0, input);
        when(reads.lockedReceipt(3, operation, key)).thenReturn(
                new LossReadRepository.Receipt(1, hash, json.writeValueAsString(response)));
    }

    private void role(Role role) {
        when(actors.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(
                3, "reader", 4, 5, Set.of(role)));
    }

    private LossViews.LossReport decide(String result) {
        return service.decide(actor, 1, 0, key, new LossInput.Decision(result, "审核通过"));
    }

    private void search(long assetVersion, long ownership, Instant time, LocalDate next) {
        var search = new LossInput.Search(assetVersion, ownership, 0, "已与原保管人核实情况", "已查找最后出现位置附近", time, next);
        service.search(actor, 1, 0, key, search);
    }

    private void recover() {
        var facts = new LossInput.RecoveryFacts(NOW, "A", null, 6, 1, true, "INTACT", true, "现场实物身份已经核实");
        service.requestRecovery(actor, 1, 0, key, new LossInput.RecoveryRequest(0, facts));
    }

    private LossViews.LossReportWithRecovery cancel() {
        return service.cancelRecovery(actor, 5, 0, key, new LossInput.Reason("撤销申请"));
    }

    private void reject(String code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(LossFailure.class).hasMessage(code);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void nonCreatorCannotCancelButAdminCanReplayAndWarehouseCanReplayClaim() {
        when(report.creatorAccountId()).thenReturn(8L);
        when(report.reportStatus()).thenReturn("SEARCHING");
        var reason = new LossInput.Reason("撤销报失");
        role(Role.EMPLOYEE);
        reject("LOSS_CREATOR_REQUIRED", () -> service.cancel(actor, 1, 0, key, reason));
        role(Role.ASSET_ADMIN);
        receipt("CANCEL:1", reason, LossViews.lossReport(json, report));
        assertThat(service.cancel(actor, 1, 0, key, reason).id()).isEqualTo("1");
        role(Role.WAREHOUSE_OPERATOR);
        when(report.approvalSnapshotJson()).thenReturn("{}");
        receipt("CLAIM:1", Map.of(), LossViews.lossReport(json, report));
        assertThat(service.claim(actor, 1, 0, key).id()).isEqualTo("1");
        verifyNoInteractions(db, assets);
    }

    @Test
    void missingRecoveryLockAndUnsuccessfulReleaseCannotAdvanceReport() {
        reject("LOSS_LOCK_CHANGED", () -> ReflectionTestUtils.invokeMethod(service, "recoveryLock", report, 3L, 1L));
        when(reads.lockedBusinessLocks(2, 1)).thenReturn(List.of(new LossReadRepository.BusinessLock(4L, 1)));
        reject("LOSS_LOCK_CHANGED", () -> ReflectionTestUtils.invokeMethod(service, "recoveryLock", report, 3L, 1L));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "release", report, "RELEASE"))
                .isInstanceOf(LossFailure.class).hasMessage("LOSS_LOCK_CHANGED");
    }

    @Test
    void retainedRepairRequiresProcessorAndRecoveryLocationsRequireApplicant() {
        role(Role.AUDIT_READ_ONLY);
        reject("LOSS_ROLE_REQUIRED", () -> service.recoveryLocations(actor, 1, 20));
        var current = actors.revalidateLocked(actor);
        for (String snapshot : List.of("{}", "{\"internalRepairSource\":{\"processorAccountId\":\"9\"}}")) {
            when(report.sourceSnapshotJson()).thenReturn(snapshot);
            reject("LOSS_REPAIR_PROCESSOR_REQUIRED", () -> ReflectionTestUtils.invokeMethod(
                    service, "requireRepairProcessor", true, report, current, "REPAIR"));
        }
        verifyNoInteractions(assets);
    }

    @ParameterizedTest
    @CsvSource({"EMPLOYEE,4,8,true", "EMPLOYEE,7,5,false", "DEPARTMENT_ASSET_MANAGER,7,5,true",
            "DEPARTMENT_ASSET_MANAGER,4,8,false"})
    void scrapEligibilityTracksSharedCustodianAndOrganization(Role role, long custodian, long org, boolean expected) {
        role(role);
        when(report.sharedResponsibleEmployeeId()).thenReturn(custodian);
        when(report.usingOrganizationId()).thenReturn(org);
        assertThat(LossScrapSourcePort.canSubmit(actors.revalidateLocked(actor), report)).isEqualTo(expected);
    }

    @Test
    void confirmedScrapNeedsFrozenVersionAndEligibleStatus() {
        var port = new LossScrapSourcePort(db, reads, json);
        when(report.reportStatus()).thenReturn("SEARCHING");
        for (long version : List.of(1L, 0L)) {
            reject("SCRAP_LOSS_SOURCE_CHANGED", () -> port.requireSubmissionEvidence(
                    actors.revalidateLocked(actor), 1, version));
        }
    }

    @Test
    void noReturnFollowupsSkipQueryAndMissingReviewDatePreventsTransfer() {
        assertThat(new ReturnLossOpening(service, db).latest(List.of())).isEmpty();
        assertThat(new InventoryLossPort.Progress("1", "SEARCHING", "2", null).transferred()).isFalse();
        assertThat(new InventoryLossPort.Progress("1", "SEARCHING", "2", TODAY).transferred()).isTrue();
        verifyNoInteractions(db);
    }

    @Test
    void repairAndFactoryReportsCannotPredatePhysicalCustody() {
        role(Role.WAREHOUSE_OPERATOR);
        var factory = mock(FactoryRepairLossPort.class);
        var internal = mock(InternalRepairLossPort.class);
        var submissions = new LossService(db, reads, json, Clock.fixed(NOW, ZoneOffset.UTC), actors, assets,
                null, null, null, null, factory, internal, null, null);
        var dispatched = mock(RepairFactoryService.LossSource.class);
        when(dispatched.dispatchedAt()).thenReturn(NOW);
        when(factory.lossSource(actor, 1, 2, 0, 0, 0, 0, 0)).thenReturn(dispatched);
        var accepted = mock(RepairService.LossSource.class);
        when(accepted.acceptedAt()).thenReturn(NOW);
        when(internal.lossSource(actor, 1, 0, 0, 0, 0)).thenReturn(accepted);
        var time = NOW.minusMillis(1);
        var external = new LossInput.FactorySubmission(0L, 0L, 0L, 0L, time, "仓库", "现场核对后确认设备遗失");
        var local = new LossInput.InternalRepairSubmission(0L, 0L, 0L, time, "仓库", "现场核对后确认设备遗失");
        reject("LOSS_FACTORY_TIME_INVALID", () -> submissions.submitFactory(actor, 1, 2, 0, key, external));
        reject("LOSS_INTERNAL_REPAIR_TIME_INVALID", () -> submissions.submitInternalRepair(actor, 1, 0, key, local));
        var opening = mock(ReturnLossOpeningPort.Opening.class);
        when(opening.processorAccountId()).thenReturn(8L);
        reject("LOSS_RETURN_PROCESSOR_REQUIRED", () -> submissions.submitReturn(actor, opening));
    }

    @Test
    void linkedReturnKeepsItsProcessorAndRestoresOriginalFollowupOnRelease() {
        role(Role.WAREHOUSE_OPERATOR);
        var returns = mock(LossReturnPort.class);
        var linked = new LossService(db, reads, json, Clock.fixed(NOW, ZoneOffset.UTC), actors, assets,
                null, null, returns, null, null, null, null, null);
        when(report.reportStatus()).thenReturn("WAITING_WAREHOUSE_CLAIM");
        when(report.sourceSnapshotJson()).thenReturn("{\"returnSource\":{\"processorAccountId\":9,\"followupId\":6}}");
        reject("LOSS_RETURN_PROCESSOR_REQUIRED", () -> linked.claim(actor, 1, 0, key));
        ReflectionTestUtils.invokeMethod(linked, "releaseInitialReport", actor, report, "CANCEL");
        verify(returns).restoreMissing(6, 2, 1);
    }

    @Test
    void confirmationRequiresSearchAfterLastSeen() {
        role(Role.WAREHOUSE_OPERATOR);
        when(report.reportStatus()).thenReturn("SEARCHING");
        String proof = "现场查找后已完成全部核对";
        var input = new LossInput.Confirmation(0, 0, 0, proof, proof, NOW.minusSeconds(61), proof, proof, proof, NOW);
        reject("LOSS_CONFIRMATION_DATE_INVALID", () -> service.confirmLost(actor, 1, 0, key, input));
    }

    @Test
    void recoveryRevalidatesDecisionProcessorVersionAndLock() {
        var recovery = mock(LossReadRepository.Recovery.class);
        when(reads.recoveryReportId(5)).thenReturn(1L);
        when(reads.lockedRecovery(5)).thenReturn(recovery);
        when(report.reportStatus()).thenReturn("CONFIRMED_LOST");
        when(reads.lockedBusinessLocks(2, 1)).thenReturn(List.of(new LossReadRepository.BusinessLock(5L, 1)));
        when(recovery.recoveryStatus()).thenReturn("PENDING_ADMIN_DECISION");
        reject("LOSS_DECISION_INVALID", () -> service.decideRecovery(actor, 5, 0, key,
                new LossInput.Decision("OTHER", "说明")));
        role(Role.WAREHOUSE_OPERATOR);
        when(report.sourceSnapshotJson()).thenReturn("{\"internalRepairSource\":{\"processorAccountId\":8}}");
        when(recovery.recoveryStatus()).thenReturn("WAITING_WAREHOUSE_CLAIM");
        reject("LOSS_INTERNAL_REPAIR_PROCESSOR_REQUIRED", () -> service.claimRecovery(actor, 5, 0, key));
        when(recovery.recoveryStatus()).thenReturn("VERIFYING");
        when(recovery.requestSnapshotJson()).thenReturn("{\"facts\":{\"condition\":\"INTACT\"}}");
        when(recovery.processorAccountId()).thenReturn(3L);
        when(recovery.assetVersion()).thenReturn(1L, 0L);
        var input = execution(NOW, true, "INTACT", "原始保管人员已核对设备");
        reject("LOSS_PROCESSOR_OR_ASSET_CHANGED", () -> service.executeRecovery(actor, 5, 0, key, input));
        reject("LOSS_LOCK_CHANGED", () -> service.executeRecovery(actor, 5, 0, key, input));
    }

    @Test
    void staleInitialReportCannotCloseTodoAndServiceFailureKeepsStatus() {
        var initial = new LossInitialPort(db, assets, json);
        assertThatThrownBy(() -> initial.cancel(1, 2, 3, NOW)).hasMessage("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        verify(db, never()).update(contains("UPDATE fams_todo"), any(Object[].class));
        var reply = new LossErrorHandler().failure(new LossFailure(503, "UNAVAILABLE"), new MockHttpServletRequest());
        assertThat(reply.getStatusCode().value()).isEqualTo(503);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void recoveryFlagComesFromRecordedTimestamp(boolean recovered) throws Exception {
        var row = mock(java.sql.ResultSet.class);
        when(row.getLong("followup_id")).thenReturn(4L);
        when(row.getString("id")).thenReturn("1");
        when(row.getTimestamp("recovered_at")).thenReturn(recovered ? Timestamp.from(NOW) : null);
        org.mockito.Mockito.doAnswer(call -> {
            call.<org.springframework.jdbc.core.RowCallbackHandler>getArgument(1).processRow(row);
            return null;
        }).when(db).query(any(org.springframework.jdbc.core.PreparedStatementCreator.class),
                any(org.springframework.jdbc.core.RowCallbackHandler.class));
        var result = new ReturnLossOpening(service, db).latest(List.of(4L));
        assertThat(result.get(4L).recovered()).isEqualTo(recovered);
    }

    @Test
    void recoveryCannotProceedWithoutExactlyOneActiveBusinessLock() {
        for (int count : List.of(0, 2)) {
            when(reads.lockedBusinessLocks(2, 1)).thenReturn(
                    java.util.Collections.nCopies(count, new LossReadRepository.BusinessLock(3L, 1)));
            reject("LOSS_LOCK_CHANGED", () -> ReflectionTestUtils.invokeMethod(service, "recoveryLock", report, 3L, 1L));
        }
    }
}
