package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetRepairPort;
import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.loan.LoanRepairPort;
import com.fams.loan.LoanReturnRepairPort;
import com.fams.proxy.ProxyReceiptPort;
import com.fams.proxy.ProxyViews;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RepairHandoverGuardTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RepairReadRepository reads = mock(RepairReadRepository.class);
    private final RepairReadRows.Header header = mock(RepairReadRows.Header.class);
    private final RequisitionActorContext identities = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final RepairFactoryGuard factory = mock(RepairFactoryGuard.class);
    private final AssetRepairPort assets = mock(AssetRepairPort.class);
    private final RepairService service = new RepairService(db, reads, null, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC), identities, assets, mock(LoanRepairPort.class), null, null, null,
            factory, null);
    private final UUID key = UUID.randomUUID();

    @BeforeEach
    void owner() {
        when(identities.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(current.roles()).thenReturn(java.util.Set.of(Role.WAREHOUSE_OPERATOR));
        when(current.id()).thenReturn(4L);
        when(current.employeeId()).thenReturn(5L);
        when(current.organizationId()).thenReturn(6L);
        when(reads.lockedHeader(1)).thenReturn(header);
        when(header.id()).thenReturn(1L);
        when(header.assetId()).thenReturn(2L);
        when(header.processorAccountId()).thenReturn(4L);
        when(header.repairStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(header.allowedMethod()).thenReturn("INTERNAL_NO_COST");
        when(header.approvalSnapshotJson()).thenReturn("{}");
        when(header.sourceSnapshotJson()).thenReturn("{}");
        when(header.timezoneId()).thenReturn("UTC");
        when(reads.lockedActiveVersions(2, 1)).thenReturn(List.of(1L));
    }

    @Test
    void returnTargetRequiresProcessingAndPhysicalHandling() {
        when(header.repairStatus()).thenReturn("COMPLETED", "WAREHOUSE_PROCESSING");
        assertThatThrownBy(() -> service.returnTarget(actor, 1)).hasMessage("REPAIR_PHYSICAL_ACCEPTANCE_REQUIRED");
        assertThatThrownBy(() -> service.returnTarget(actor, 1)).hasMessage("REPAIR_PHYSICAL_ACCEPTANCE_REQUIRED");
    }

    @ParameterizedTest
    @CsvSource({"1,0", "0,1"})
    void staleOwnershipOrAssetProducesMiniConflictWithLatestProcessor(long owner, long asset) {
        when(actor.requestId()).thenReturn(key);
        when(actor.miniToken()).thenReturn("test");
        when(header.ownershipVersion()).thenReturn(owner);
        when(header.assetVersion()).thenReturn(asset);
        when(reads.latestEventForShare(1)).thenReturn(
                new RepairReadRows.ConflictEvent("operator", java.time.LocalDateTime.ofInstant(NOW, ZoneOffset.UTC)));
        var failure = assertThrows(RepairConflict.class, () -> deliver(1, 2, 3));
        assertThat(failure.getMessage()).isEqualTo("REPAIR_OWNERSHIP_OR_ASSET_CHANGED");
        assertThat(failure.fields()).containsEntry("readOnlyUrl", "/api/v1/mini/repairs/1")
                .containsEntry("processedBy", "operator").containsEntry("processedAt", NOW.toString());
        verify(db, never()).update(startsWith("UPDATE fams_repair_request"), any(Object[].class));
    }

    @Test
    void lockAndApprovalScopeAreRequiredEvenWhenVersionMatches() {
        when(reads.lockedActiveVersions(2, 1)).thenReturn(List.of(9L));
        assertThatThrownBy(() -> deliver(1, 2, 3)).hasMessage("REPAIR_LOCK_CHANGED");
        when(reads.lockedActiveVersions(2, 1)).thenReturn(List.of(1L));
        when(header.allowedMethod()).thenReturn("FACTORY_ONLY");
        assertThatThrownBy(() -> deliver(1, 2, 3)).hasMessage("REPAIR_APPROVAL_SCOPE_INVALID");
        verify(db, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void awayAcceptanceRequiresFreshPhysicalEventAtMillisecondPrecision() {
        when(header.createdAt()).thenReturn(java.time.LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        for (var invalid : List.of(NOW.plusNanos(1), NOW.minusMillis(1), NOW.plusMillis(2001))) {
            var input = new RepairInput.AwayAcceptance(0, 0, 1, null, "A", 2, 1, invalid, "交接对象与实物均已核对");
            assertThatThrownBy(() -> service.acceptAway(actor, 1, 0, key, input))
                    .hasMessage("REPAIR_PHYSICAL_TIME_INVALID");
        }
        verify(db, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void repeatedPhysicalHandlingIsRejectedBeforeWritingAnotherRecord() {
        when(actor.requestId()).thenReturn(key);
        when(db.queryForList(contains("fams_repair_physical_handling"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(1L));
        var input = new RepairInput.AwayAcceptance(0, 0, 1, null, "A", 2, 1, NOW, "交接对象与实物均已核对");
        assertThatThrownBy(() -> service.acceptAway(actor, 1, 0, key, input))
                .hasMessage("REPAIR_PHYSICAL_ALREADY_RECORDED");
        verify(db, never()).update(startsWith("INSERT INTO fams_repair_physical_handling"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"5,,,false,true", ",5,,false,true", ",,6,true,true", ",,9,true,false", ",,6,false,false"})
    void unapprovedRepairIsNotVisibleByWarehouseRoleAlone(Long owner, Long departmentOwner, Long org,
            boolean manager, boolean allowed) {
        when(current.has(Role.DEPARTMENT_ASSET_MANAGER)).thenReturn(manager);
        Runnable check = () -> ReflectionTestUtils.invokeMethod(service, "requireVisible",
                current, false, 8L, owner, departmentOwner, org, false);
        if (allowed) {
            assertThatCode(check::run).doesNotThrowAnyException();
        } else {
            assertThatThrownBy(check::run).hasMessage("REPAIR_NOT_VISIBLE");
        }
    }

    @Test
    void visibilityDoesNotGrantCreatorCancellation() {
        var reason = new RepairInput.Reason("请求撤销");
        assertThatThrownBy(() -> service.cancel(actor, 1, 0, key, reason)).hasMessage("REPAIR_CREATOR_REQUIRED");
    }

    @ParameterizedTest
    @CsvSource({"9,0,REFUSED", "0,9,REFUSED", "0,0,RECEIVED"})
    void recollectionRequiresCurrentVersionsAndOutstandingReceipt(long asset, long owner, String state) {
        var handover = mock(RepairReadRows.Handover.class);
        when(reads.lockedReturnHandover(1, 3)).thenReturn(handover);
        when(handover.handoverStatus()).thenReturn(state);
        var input = new RepairInput.ReturnRecollection(3, asset, owner, 1, "A", 2, 1, NOW, "已核对实物和交付记录信息");
        assertThatThrownBy(() -> service.recollectReturn(actor, 1, 0, key, input))
                .hasMessage("REPAIR_RETURN_RECEIPT_CHANGED");
        verify(db, never()).update(startsWith("UPDATE"), any(Object[].class));
    }

    @Test
    void deliveryRevalidatesPhysicalHandlingAndEachReferenceVersion() {
        assertThatThrownBy(() -> deliver(1, 2, 3)).hasMessage("REPAIR_PHYSICAL_ACCEPTANCE_REQUIRED");
        when(db.queryForList(contains("FROM fams_repair_physical_handling"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(1L));
        when(factory.latestPhysicalTime(eq(1L), any())).thenReturn(NOW.minusSeconds(60));
        var recipient = new AssetRepairPort.ReturnTarget("PERSONAL", "5", "人员", 1, "6", "部门", 2,
                "7", "位置", 3, "8");
        when(assets.returnTarget(2, 0, "{}")).thenReturn(recipient);
        assertThatThrownBy(() -> deliver(9, 2, 3)).hasMessage("REPAIR_RETURN_TARGET_CHANGED");
        assertThatThrownBy(() -> deliver(1, 9, 3)).hasMessage("REPAIR_RETURN_TARGET_CHANGED");
        assertThatThrownBy(() -> deliver(1, 2, 9)).hasMessage("REPAIR_RETURN_TARGET_CHANGED");
        verify(db, never()).update(startsWith("INSERT"), any(Object[].class));
    }

    private void deliver(long employee, long org, long location) {
        var input = new RepairInput.ReturnDelivery(0, 0, 1, null, employee, org, location, "A", NOW, "交接对象与实物均已核对");
        service.deliverReturn(actor, 1, 0, key, input);
    }

    @ParameterizedTest
    @CsvSource({"CLOSED,true,REPAIR_PROXY_RECEIPT_NOT_PENDING",
            "WAREHOUSE_PROCESSING,false,REPAIR_PROXY_RECEIPT_NOT_PENDING",
            "WAREHOUSE_PROCESSING,true,REPAIR_RETURN_RECEIPT_CHANGED"})
    void proxyReturnRequiresPhysicalHandlingAndCurrentAsset(String status, boolean handled, String code) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(header.repairStatus()).thenReturn(status);
        when(db.queryForList(contains("fams_repair_physical_handling"), eq(Long.class), eq(1L)))
                .thenReturn(handled ? List.of(1L) : List.of());
        var handover = mock(RepairReadRows.Handover.class);
        when(reads.lockedOutstandingReturn(1)).thenReturn(handover);
        when(handover.handoverStatus()).thenReturn("WAITING_RECEIPT");
        when(handover.beforeAssetVersion()).thenReturn(9L);
        when(reads.lockedActiveVersions(2, 1)).thenReturn(List.of(1L));
        assertThatThrownBy(() -> service.proxySnapshot(actor, 1, 2, false))
                .isInstanceOf(RepairFailure.class).hasMessage(code);
        verify(db, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void proxyReceiptCannotSwitchAsset() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        assertThatThrownBy(() -> service.proxySnapshot(actor, 1, 3, false))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_PROXY_RECEIPT_NOT_PENDING");
        org.mockito.Mockito.verifyNoInteractions(db, assets);
    }

    @Test
    void unavailableDeclarationRequiresCurrentOwnerAndSubstantiveReason() {
        when(actor.requestId()).thenReturn(key);
        assertThatThrownBy(() -> service.declareUnavailable(actor, 1, 0, key,
                new RepairReassignmentController.Unavailability(1L, "人员调离"))).hasMessage("REPAIR_OWNERSHIP_CHANGED");
        assertThatThrownBy(() -> service.declareUnavailable(actor, 1, 0, key,
                new RepairReassignmentController.Unavailability(0L, " a ")))
                .hasMessage("REPAIR_UNAVAILABILITY_REASON_REQUIRED");
    }

    @Test
    void warehouseRoleDoesNotImplyCreatorRights() {
        when(header.creatorAccountId()).thenReturn(8L);
        assertThatThrownBy(() -> service.cancel(actor, 1, 0, key, new RepairInput.Reason("原因已消除")))
                .hasMessage("REPAIR_CREATOR_REQUIRED");
        assertThatThrownBy(() -> service.photoUploader(actor, 1)).hasMessage("REPAIR_CREATOR_REQUIRED");
        assertThatThrownBy(() -> service.registerPhoto(actor, 1, 0, key, "a.png", null))
                .hasMessage("REPAIR_CREATOR_REQUIRED");
    }

    @ParameterizedTest
    @CsvSource({"REFUSED,0", "WAITING_RECEIPT,2"})
    void staleOrAlreadyRefusedReceiptCannotUpdateCard(String status, long version) {
        var handover = mock(RepairReadRows.Handover.class);
        when(handover.targetSnapshotJson()).thenReturn("""
                {"receiverAccountId":4,"employeeId":5,"organizationId":6,"custodyType":"PERSONAL"}
                """);
        when(handover.handoverStatus()).thenReturn(status);
        when(reads.lockedReturnHandover(1, 3)).thenReturn(handover);
        var input = new RepairInput.ReturnReceipt(3, version, 1, null, true, "A", NOW, "已核对设备身份并接收");
        assertThatThrownBy(() -> service.receiveReturn(actor, 1, 0, key, input, false))
                .hasMessage("REPAIR_RETURN_RECEIPT_CHANGED");
        verifyNoInteractions(assets);
    }

    @Test
    void matchingClaimAndCreatorCancellationDoNotReapply() {
        when(header.creatorAccountId()).thenReturn(4L);
        var reason = new RepairInput.Reason("故障已解除");
        for (String action : List.of("CLAIM:1", "CANCEL:1")) {
            Object input = action.startsWith("CLAIM") ? Map.of() : reason;
            String digest = ReflectionTestUtils.invokeMethod(service, "hash", action, 0L, input);
            when(reads.lockedReceipt(4, action, key)).thenReturn(
                    new RepairReadRows.Receipt(1, digest, "{\"id\":\"1\",\"version\":3,\"assetVersion\":2,\"ownershipVersion\":1}"));
        }
        assertThat(service.claim(actor, 1, 0, key).version()).isEqualTo(3);
        assertThat(service.cancel(actor, 1, 0, key, reason).version()).isEqualTo(3);
        verifyNoInteractions(db);
    }

    @Test
    void invalidFaultPrecisionAndFutureTimeRejectBeforeSubmission() {
        for (Instant invalid : List.of(NOW.plusNanos(1), NOW.plusSeconds(3))) {
            var input = new RepairInput.Submission(2, 0, "现场故障", "HIGH", invalid);
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "submitSource", actor, key, input, null))
                    .hasMessage("REPAIR_FAULT_INVALID");
        }
        verifyNoInteractions(assets);
    }

    @Test
    void missingParametersStaleLockAndFailedReleaseAreConflicts() {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "parameterZone"))
                .hasMessage("REPAIR_PARAMETERS_REQUIRED");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "lock", header, 2L))
                .hasMessage("REPAIR_LOCK_CHANGED");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "release", header, "CANCEL"))
                .hasMessage("REPAIR_LOCK_CHANGED");
        var node = new ObjectMapper().createObjectNode().putNull("value");
        for (String keyName : List.of("value", "absent")) {
            Long reference = ReflectionTestUtils.invokeMethod(service, "reference", node, keyName);
            assertThat(reference).isNull();
        }
    }

    @Test
    void missingPhotoProviderStillAllowsRepairDetail() {
        var providers = new StaticListableBeanFactory();
        var reader = new RepairService(db, reads, null, new ObjectMapper(), Clock.systemUTC(), identities, assets,
                mock(LoanRepairPort.class), null, providers.getBeanProvider(AttachmentEvidencePort.class), null, factory, null);
        when(header.creatorAccountId()).thenReturn(4L);
        var detail = reader.getDetail(actor, 1);
        assertThat(detail.photosAvailable()).isFalse();
        assertThat(detail.photos()).isEmpty();
    }

    @Test
    void physicalAcceptanceAndLockMustPrecedeClosingOrScrapping() {
        var input = new RepairInput.Inbound(0, 0, 1, null, "A", 2, 0, 3, 0, NOW, "实物入库");
        assertThatThrownBy(() -> service.closeInbound(actor, 1, 0, key, input)).hasMessage("REPAIR_ACCEPTANCE_REQUIRED");
        assertThatThrownBy(() -> service.scrapSource(actor, 1, 0, 0, 0, 1))
                .hasMessage("REPAIR_PHYSICAL_ACCEPTANCE_REQUIRED");
        var time = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        when(header.acceptedAt()).thenReturn(time);
        when(reads.latestApprovedTarget(1)).thenReturn(new RepairReadRows.Target(1L, 1L, 2L, "{}", 4L, 5L,
                6L, "PERSONAL", 7, time));
        assertThat(service.scrapSource(actor, 1, 0, 0, 0, 1).contextJson()).contains("approvedReturnTarget");
        when(reads.lockedActiveVersions(2, 1)).thenReturn(List.of());
        assertThatThrownBy(() -> service.scrapSource(actor, 1, 0, 0, 0, 1)).hasMessage("REPAIR_LOCK_CHANGED");
    }

    @Test
    void lossLockCannotBeReusedAfterAnotherTransition() {
        var loss = mock(LossRepairPort.Source.class);
        var input = new RepairInput.Submission(2, 0, "现场故障", "HIGH", NOW);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "lockSubmissionSource",
                loss, input, 1L, NOW, 3L)).hasMessage("REPAIR_LOSS_LOCK_CHANGED");
    }

    @Test
    void administratorCanReplayOtherCreatorsCancellationAndOwnerCanReplayReturnActions() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(header.creatorAccountId()).thenReturn(8L);
        var cancel = new RepairInput.Reason("设备已恢复");
        var delivery = new RepairInput.ReturnDelivery(0, 0, 1, null, 1, 1, 1, "A", NOW, "现场交接");
        var recollect = new RepairInput.ReturnRecollection(1, 0, 0, 1, "A", 2, 0, NOW, "现场收回");
        for (var entry : Map.of("CANCEL:1", cancel, "RETURN_DELIVER:1", delivery, "RETURN_RECOLLECT:1", recollect)
                .entrySet()) {
            String digest = ReflectionTestUtils.invokeMethod(service, "hash", entry.getKey(), 0L, entry.getValue());
            when(reads.lockedReceipt(4, entry.getKey(), key)).thenReturn(new RepairReadRows.Receipt(1, digest,
                    "{\"id\":\"1\",\"version\":3,\"assetVersion\":2,\"ownershipVersion\":1}"));
        }
        assertThat(service.cancel(actor, 1, 0, key, cancel).version()).isEqualTo(3);
        assertThat(service.deliverReturn(actor, 1, 0, key, delivery).version()).isEqualTo(3);
        assertThat(service.recollectReturn(actor, 1, 0, key, recollect).version()).isEqualTo(3);
        verifyNoInteractions(db);
    }

    @Test
    void receiverAndCostPolicyIndependentlyGateActions() {
        when(header.acceptedAt()).thenReturn(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        var policy = new RepairDetailPolicy(current, header, 1L, null);
        var receiver = new RepairDetailPolicy.ReturnAccess(true, true);
        var handling = new RepairDetailPolicy.Handling(false, true, false);
        var actions = policy.actions(handling, receiver, false, null);
        assertThat(actions.closeInbound()).isTrue();
        assertThat(actions.requestScrap()).isFalse();
        assertThat(actions.receiveReturn()).isFalse();
        when(header.repairStatus()).thenReturn("WAITING_WAREHOUSE_CLAIM");
        assertThat(policy.actions(handling, receiver, false, null).claim()).isTrue();
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(false);
        assertThat(policy.actions(handling, receiver, false, null).claim()).isFalse();
    }

    @Test
    void approvedReturnTargetSurvivesReassignment() {
        var time = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        when(header.acceptedAt()).thenReturn(time);
        when(factory.dispatchedIdentity(1, 2, 0)).thenReturn(true);
        when(reads.latestApprovedTarget(1)).thenReturn(new RepairReadRows.Target(
                9L, 1L, 2L, "{}", 4L, 5L, 6L, "PERSONAL", 7, time));
        RepairViews.ReassignmentSnapshot result = ReflectionTestUtils.invokeMethod(service, "reassignmentSnapshot", header);
        assertThat(result.approvedTargetId()).isEqualTo("9");
    }

    @Test
    void proxyEvidenceCannotBeAppliedToDifferentSnapshot() {
        var proxy = spy(service);
        var snapshot = new ProxyViews.RepairSnapshot("REPAIR", "1", "2", "2", 1, 1, "4", 1,
                "A", "3", null, "5", null, null, null, 0L);
        doReturn(snapshot).when(proxy).proxySnapshot(actor, 1, 2, true);
        assertThatThrownBy(() -> proxy.proxyReceipt(actor, 1, 2, null, "A", 8, null))
                .hasMessage("PROXY_RECEIPT_SCOPE_CHANGED");
        verifyNoInteractions(assets);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void delegatedSignatureDoesNotRecordEmployeeAsDirectSigner(boolean delegated) {
        var proof = new ProxyReceiptPort.ExecutionEvidence(NOW, "签收人", 7L, delegated, 8, "{}", "[]");
        var handover = mock(RepairReadRows.Handover.class);
        ReflectionTestUtils.invokeMethod(service, "recordProxyHandover", proof, 9L, current, handover, 1L);
        var calls = org.mockito.Mockito.mockingDetails(db).getInvocations().stream()
                .filter(call -> call.getArgument(0, String.class).startsWith("INSERT INTO")).toList();
        assertThat(calls).hasSize(1);
        assertThat(calls.getFirst().getArguments()[5]).isEqualTo(delegated ? null : 7L);
    }

    @Test
    void scrappingLinkedRepairAdvancesReturnOriginAndPreservesLoanVersion() {
        var returns = mock(LoanReturnRepairPort.class);
        var loans = mock(LoanRepairPort.class);
        var operations = mock(RepairFactoryService.class);
        var linked = new RepairService(db, reads, null, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC),
                identities, assets, loans, returns, null, null, factory, operations);
        when(actor.requestId()).thenReturn(key);
        when(reads.returnOrigin(1)).thenReturn(new RepairReadRows.ReturnOrigin(5, "{}"));
        ReflectionTestUtils.invokeMethod(linked, "finishFromScrap", actor, current, header, 0L, 0L, 7L);
        verify(returns).progress(5, 1, "COMPLETED", null);
        var loan = new LoanRepairPort.Context(9, 3, 5, 6, LocalDate.EPOCH);
        when(loans.open(2)).thenReturn(loan, null);
        linked.factoryScrapSource(actor, 1, 3, 4, 0, 0, 0, 0, 1);
        linked.factoryScrapSource(actor, 1, 3, 4, 0, 0, 0, 0, 1);
        verify(loans).requireIdentity(2, null, loan.version());
        verify(loans).requireIdentity(2, null, null);
    }
}
