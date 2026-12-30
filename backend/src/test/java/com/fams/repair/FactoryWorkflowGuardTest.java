package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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

import com.fams.asset.AssetFactoryRepairPort;
import com.fams.auth.RepairCostAccess;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.product.contract.model.AssetCreateRequest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class FactoryWorkflowGuardTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 1, 1);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RepairFactoryHeaderRepository headers = mock(RepairFactoryHeaderRepository.class);
    private final RepairFactoryScopeRepository scopes = mock(RepairFactoryScopeRepository.class);
    private final RepairFactoryRoundRepository rounds = mock(RepairFactoryRoundRepository.class);
    private final RepairFactoryRoundRepository.Round round = mock(RepairFactoryRoundRepository.Round.class);
    private final RepairFactoryReplacementRepository replacements = mock(RepairFactoryReplacementRepository.class);
    private final RepairFactoryGuard guard = mock(RepairFactoryGuard.class);
    private final RepairCostAccess costs = mock(RepairCostAccess.class);
    private final UUID key = UUID.randomUUID();
    private final RepairFactoryService service = new RepairFactoryService(costs, db,
            mock(RepairFactoryFactsRepository.class),
            mock(RepairReadRepository.class), null, headers, scopes, rounds, replacements, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC), actors, mock(AssetFactoryRepairPort.class), guard, null, null, null, null);

    @BeforeEach
    void processing() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(actor.requestId()).thenReturn(key);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(current.id()).thenReturn(5L);
        header("WAREHOUSE_PROCESSING", "INTERNAL_OR_FACTORY", "{}", 5L);
        when(headers.lockVersions(2, 1)).thenReturn(List.of(6L));
        when(rounds.lock(1, 7)).thenReturn(round);
        when(rounds.lockLatestId(1)).thenReturn(7L);
        when(round.id()).thenReturn(7L);
        when(round.assetId()).thenReturn(2L);
        when(round.roundStatus()).thenReturn("DISPATCHED");
        when(round.dispatchedAt()).thenReturn(NOW.minusSeconds(10));
    }

    private void header(String status, String method, String approval, Long processor) {
        when(headers.lock(1)).thenReturn(new RepairFactoryHeaderRepository.Header(1, 2, 3, 4, 8,
                status, processor, method, approval, "UTC", LocalDateTime.ofInstant(NOW, ZoneOffset.UTC)));
    }

    @Test
    void initialApprovalRequiresAdminCurrentDecisionAndNoExistingScope() {
        reject("REPAIR_FACTORY_ADMIN_REQUIRED", () -> approve(2));
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        String unavailable = "REPAIR_FACTORY_INITIAL_SCOPE_NOT_AVAILABLE";
        reject(unavailable, () -> approve(1));
        header("WAREHOUSE_PROCESSING", "INTERNAL", "{}", 5L);
        reject(unavailable, () -> approve(2));
        header("WAREHOUSE_PROCESSING", "INTERNAL_OR_FACTORY", null, 5L);
        reject(unavailable, () -> approve(2));
        header("CLOSED", "INTERNAL_OR_FACTORY", "{}", 5L);
        reject(unavailable, () -> approve(2));
        header("WAREHOUSE_PROCESSING", "INTERNAL_OR_FACTORY", "{}", 5L);
        scope("PENDING");
        reject(unavailable, () -> approve(2));
        when(scopes.lockLatest(1, "PENDING")).thenReturn(null);
        scope("APPROVED");
        reject(unavailable, () -> approve(2));
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void unlimitedScopePersistsWithoutInventingACeiling() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(costs.mayRead(current)).thenReturn(true);
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(9L);
        service.approveInitially(actor, 1, 2, "同意返厂", "UNLIMITED", null);
        verify(db).update(contains("INSERT INTO fams_repair_factory_scope"), any(Object[].class));
        verify(db).update(contains("INSERT INTO fams_repair_factory_event"), any(Object[].class));
    }

    private void approve(long version) {
        service.approveInitially(actor, 1, version, "同意返厂", "NO_COST", null);
    }

    private RepairFactoryScopeRepository.Scope scope(String state) {
        var scope = mock(RepairFactoryScopeRepository.Scope.class);
        when(scope.id()).thenReturn(9L);
        when(scope.version()).thenReturn(10L);
        when(scopes.lockLatest(1, state)).thenReturn(scope);
        return scope;
    }

    @Test
    void creationChecksApprovalLockAndHandlingBeforeExpectedReturnDate() {
        String unavailable = "REPAIR_FACTORY_ROUND_NOT_AVAILABLE";
        reject(unavailable, () -> create(TODAY));
        var approved = scope("APPROVED");
        when(approved.id()).thenReturn(8L);
        reject(unavailable, () -> create(TODAY));
        when(approved.id()).thenReturn(9L);
        when(approved.version()).thenReturn(11L);
        reject(unavailable, () -> create(TODAY));
        when(approved.version()).thenReturn(10L);
        scope("PENDING");
        reject(unavailable, () -> create(TODAY));
        when(scopes.lockLatest(1, "PENDING")).thenReturn(null);
        when(guard.active(1)).thenReturn(round);
        reject(unavailable, () -> create(TODAY));
        when(guard.active(1)).thenReturn(null);
        reject(unavailable, () -> create(TODAY));
        handled();
        handover(true);
        reject(unavailable, () -> create(TODAY));
        handover(false);
        reject("REPAIR_FACTORY_EXPECTED_DATE_INVALID", () -> create(TODAY.minusDays(1)));
        reject("REPAIR_FACTORY_EXPECTED_DATE_INVALID", () -> create(LocalDate.of(10000, 1, 1)));
    }

    @Test
    void roundRequiresCurrentOwnerAndExactlyOneLiveLock() {
        when(headers.lockVersions(2, 1)).thenReturn(List.of());
        reject("REPAIR_FACTORY_LOCK_CHANGED", () -> create(TODAY));
        when(headers.lockVersions(2, 1)).thenReturn(List.of(6L, 7L));
        reject("REPAIR_FACTORY_LOCK_CHANGED", () -> create(TODAY));
        header("WAREHOUSE_PROCESSING", "INTERNAL_OR_FACTORY", "{}", null);
        reject("REPAIR_FACTORY_NOT_PROCESSOR", () -> create(TODAY));
        when(headers.lock(1)).thenReturn(null);
        reject("REPAIR_NOT_FOUND", () -> create(TODAY));
    }

    private void create(LocalDate expected) {
        var input = new RepairFactoryInput.RoundCreation(9, 10, 4, 8, 6, "厂家", "联系", "123", expected, "设备故障");
        service.createRound(actor, 1, 3, key, input);
    }

    @Test
    void lossHandoffAndRestorationRequireTheSameAssetAndDispatchedRound() {
        String changed = "REPAIR_FACTORY_LOSS_SOURCE_CHANGED";
        reject(changed, () -> handoff(2, 4, 9));
        reject(changed, () -> handoff(9, 4, 5));
        reject(changed, () -> handoff(2, 9, 5));
        reject(changed, () -> service.restoreFromLoss(actor, 1, 7, 9, 10));
        when(round.roundStatus()).thenReturn("RECEIVED");
        reject(changed, () -> handoff(2, 4, 5));
        reject(changed, this::restore);
        when(round.roundStatus()).thenReturn("DISPATCHED");
        when(round.assetId()).thenReturn(9L);
        reject(changed, () -> handoff(2, 4, 5));
        reject(changed, this::restore);
        when(round.assetId()).thenReturn(2L);
        reject("REPAIR_FACTORY_LOCK_CHANGED", () -> handoff(2, 4, 5));
        reject("REPAIR_FACTORY_LOCK_CHANGED", this::restore);
        header("CLOSED", "INTERNAL_OR_FACTORY", "{}", 5L);
        reject(changed, this::restore);
        when(rounds.lock(1, 7)).thenReturn(null);
        reject("REPAIR_FACTORY_ROUND_NOT_FOUND", this::restore);
    }

    private void handoff(long asset, long version, long processor) {
        var source = new RepairFactoryService.LossSource(1, 7, asset, version, processor, NOW);
        service.handoffToLoss(actor, source, 10, 6);
    }

    private void restore() {
        service.restoreFromLoss(actor, 1, 7, 2, 10);
    }

    @Test
    void replacementRequiresOriginalIdentityAndEligiblePhase() {
        String phase = "REPAIR_FACTORY_REPLACEMENT_PHASE_INVALID";
        reject("REPAIR_FACTORY_REPLACEMENT_IDENTITY_REQUIRED", () -> replace(false, "CONTINUES_REPAIR", NOW));
        when(round.version()).thenReturn(1L);
        reject(phase, () -> replace(true, "CONTINUES_REPAIR", NOW));
        when(round.version()).thenReturn(0L);
        when(round.roundStatus()).thenReturn("CANCELLED");
        reject(phase, () -> replace(true, "CONTINUES_REPAIR", NOW));
        when(round.roundStatus()).thenReturn("DISPATCHED");
        when(replacements.lockDestroyedOriginal(1, 7)).thenReturn(true);
        reject(phase, () -> replace(true, "CONTINUES_REPAIR", NOW));
        when(replacements.lockDestroyedOriginal(1, 7)).thenReturn(false);
        when(replacements.existsForRound(7)).thenReturn(true);
        reject(phase, () -> replace(true, "CONTINUES_REPAIR", NOW));
    }

    @Test
    void replacementCannotBackdateOrDestroyAnAlreadyReceivedOriginal() {
        String disposition = "REPAIR_FACTORY_REPLACEMENT_DISPOSITION_INVALID";
        reject(disposition, () -> replace(true, "OTHER", NOW));
        when(round.roundStatus()).thenReturn("RECEIVED");
        reject(disposition, () -> replace(true, "FACTORY_DESTROYED", NOW));
        reject("REPAIR_FACTORY_PHYSICAL_TIME_INVALID", () -> replace(true, "CONTINUES_REPAIR", NOW.minusSeconds(11)));
        reject("REPAIR_FACTORY_REPLACEMENT_TIME_INVALID", () -> replace(true, "CONTINUES_REPAIR", NOW.plusMillis(1)));
    }

    private void replace(boolean checked, String method, Instant observed) {
        var input = new RepairFactoryInput.ReplacementFact(0L, 4L, 8L, 6L, method, observed, List.of(key),
                "已核对换机凭证与实物序列号", new AssetCreateRequest(), TODAY, 1L, 1L, 2L, 1L, checked);
        service.recordReplacement(actor, 1, 7, 3, key, input);
    }

    @Test
    void partsOnlyOnLatestReceivedRoundWithoutOutstandingHandover() {
        when(round.roundStatus()).thenReturn("RECEIVED");
        handover(true);
        assertThat(parts()).isFalse();
        handover(false);
        assertThat(parts()).isFalse();
        handled();
        assertThat(parts()).isFalse();
        when(db.queryForList(contains("FROM fams_repair_factory_round"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(8L)).thenReturn(List.of(7L));
        assertThat(parts()).isFalse();
        assertThat(parts()).isTrue();
    }

    private boolean parts() {
        return Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(service, "partsPhase", 1L, round));
    }

    private void handled() {
        when(db.queryForList(contains("FROM fams_repair_physical_handling"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(1L));
    }

    private void handover(boolean present) {
        when(db.queryForList(contains("FROM fams_repair_return_handover"), eq(Long.class), eq(1L)))
                .thenReturn(present ? List.of(1L) : List.of());
    }

    @ParameterizedTest
    @CsvSource({",false,,ASSESSMENT", "1,true,,ASSESSMENT", ",true,1,SCOPE", "2,false,1,SCOPE", "1,false,,SCOPE"})
    void assessmentMustMatchRecordedCost(BigDecimal actual, boolean unassessed, BigDecimal recorded, String failure) {
        var input = mock(RepairFactoryInput.OriginalReceipt.class);
        when(input.costUnassessed()).thenReturn(unassessed);
        reject("REPAIR_FACTORY_COST_" + failure + "_REQUIRED",
                () -> ReflectionTestUtils.invokeMethod(RepairFactoryService.class,
                        "verifyAssessedCost", actual, input, recorded));
        when(input.costUnassessed()).thenReturn(false);
        assertThatCode(() -> ReflectionTestUtils.invokeMethod(RepairFactoryService.class,
                "verifyAssessedCost", BigDecimal.ONE, input, new BigDecimal("1.00"))).doesNotThrowAnyException();
    }

    private void reject(String code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(RepairFailure.class).hasMessage(code);
    }

    @ParameterizedTest
    @CsvSource({"CLOSED,DISPATCHED,true,false", "WAREHOUSE_PROCESSING,RECEIVED,true,true",
            "WAREHOUSE_PROCESSING,DISPATCHED,false,true"})
    void scrapNeedsProcessingDispatchAndLock(String status, String phase, boolean locked, boolean recordable) {
        header(status, "INTERNAL_OR_FACTORY", "{}", 5L);
        when(round.roundStatus()).thenReturn(phase);
        when(headers.findLockVersion(2, 1)).thenReturn(locked ? 6L : null);
        var page = service.replacements(actor, 1, 7);
        assertThat(page.canRecord()).isEqualTo(recordable);
        assertThat(page.canRequestScrap()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"6,0,false,REPAIR_FACTORY_SCOPE_BASIS_CHANGED",
            "5,1,false,REPAIR_FACTORY_COST_SCOPE_REQUIRED", "5,0,true,REPAIR_FACTORY_SCOPE_BASIS_CHANGED"})
    void approvalRechecksProcessorCostLimitAndBasis(long processor, int total, boolean changed, String code) {
        var input = new RepairFactoryInput.ScopeDecision(9, 10, "APPROVE", "批准返厂");
        var original = new ObjectMapper().createObjectNode().put("assetVersion", 4)
                .put("ownershipVersion", 8).put("processorAccountId", processor);
        if (changed) {
            original.putObject("costBasis").put("confirmedTotal", "1.00");
        }
        when(db.queryForList(contains("SELECT actual_cost"), eq(BigDecimal.class), eq(1L)))
                .thenReturn(List.of(BigDecimal.valueOf(total)));
        var pending = scope("PENDING");
        reject(code, () -> ReflectionTestUtils.invokeMethod(service, "validateScopeApproval",
                input, headers.lock(1), original, actor, current, pending));
    }

    @Test
    void legacyApprovalWithoutCostBasisStillChecksCurrentExpense() {
        var input = new RepairFactoryInput.ScopeDecision(9, 10, "APPROVE", "批准返厂");
        var original = new ObjectMapper().createObjectNode().put("assetVersion", 4)
                .put("ownershipVersion", 8).put("processorAccountId", 5);
        var pending = scope("PENDING");
        ReflectionTestUtils.invokeMethod(service, "validateScopeApproval",
                input, headers.lock(1), original, actor, current, pending);
        verify(db).queryForList(contains("SELECT actual_cost"), eq(BigDecimal.class), eq(1L));
    }

    @Test
    void approvalAndRoundRevalidateStatusAndAssetBeforeWriting() {
        for (String status : List.of("CLOSED", "WAREHOUSE_PROCESSING")) {
            header(status, "INTERNAL_OR_FACTORY", null, 5L);
            reject("REPAIR_FACTORY_VERSION_CONFLICT", () -> ReflectionTestUtils.invokeMethod(
                    service, "processing", actor, current, headers.lock(1), 3L));
        }
        reject("REPAIR_FACTORY_ROUND_CHANGED", () -> ReflectionTestUtils.invokeMethod(
                service, "roundGuard", actor, current, headers.lock(1), round, 0L, "RECEIVED"));
        when(round.assetId()).thenReturn(3L);
        reject("REPAIR_FACTORY_ROUND_CHANGED", () -> ReflectionTestUtils.invokeMethod(
                service, "roundGuard", actor, current, headers.lock(1), round, 0L, "DISPATCHED"));
        reject("REPAIR_FACTORY_VERSION_CONFLICT", () -> ReflectionTestUtils.invokeMethod(
                service, "advance", actor, current, headers.lock(1), "UPDATE", null, null, Map.of(), Role.ASSET_ADMIN));
    }

    @Test
    void dispatchRejectsPendingApprovalOrPastDueDate() {
        var input = new RepairFactoryInput.Dispatch(0, 4, 8, 6, "A", null, NOW, List.of(key), "已核对设备原始信息");
        scope("PENDING");
        reject("REPAIR_FACTORY_SCOPE_PENDING", () -> ReflectionTestUtils.invokeMethod(
                service, "verifyDispatch", 1L, round, input, headers.lock(1), current, 7L));
        when(scopes.lockLatest(1, "PENDING")).thenReturn(null);
        scope("APPROVED");
        when(round.createdAt()).thenReturn(NOW.minusSeconds(10));
        when(round.expectedReturnDate()).thenReturn(TODAY.minusDays(1));
        reject("REPAIR_FACTORY_EXPECTED_DATE_INVALID", () -> ReflectionTestUtils.invokeMethod(
                service, "verifyDispatch", 1L, round, input, headers.lock(1), current, 7L));
    }

    @Test
    void outstandingReturnPreventsNewScope() {
        handled();
        handover(true);
        Boolean ready = ReflectionTestUtils.invokeMethod(service, "readyForScope", 1L, true, null, null, true);
        assertThat(ready).isFalse();
    }

    @Test
    void unavailableEvidenceAndUnverifiedPartsCannotBeReadOrAttached() {
        reject("REPAIR_FACTORY_EVIDENCE_NOT_FOUND", () -> service.evidenceAccess(actor, 1, 7, key));
        var input = mock(RepairFactoryInput.PartsFact.class);
        reject("REPAIR_FACTORY_ORIGINAL_RECEIPT_REQUIRED",
                () -> ReflectionTestUtils.invokeMethod(service, "verifiedPartDetails", input));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "count", "unsupported", 1L))
                .isInstanceOf(IllegalArgumentException.class);
        Object time = ReflectionTestUtils.invokeMethod(service, "fileTime", NOW);
        assertThat(time).isEqualTo(NOW.toString());
    }

    @Test
    void matchingReceiptsReturnBeforeMutatingScopeOrRound() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(costs.mayRead(current)).thenReturn(true);
        var request = new RepairFactoryInput.ScopeRequest(4, 8, 6, "需要返厂");
        var approve = new RepairFactoryInput.ScopeDecision(9, 0, "APPROVE", "同意返厂");
        var withdraw = new RepairFactoryInput.ScopeDecision(9, 0, "WITHDRAW", "撤销申请");
        var cancel = new RepairFactoryInput.RoundCancellation(0, 4, 8, 6, "取消返厂");
        receipt("FACTORY_SCOPE_REQUEST:1", request);
        receipt("FACTORY_SCOPE_DECIDE:1", approve);
        receipt("FACTORY_SCOPE_WITHDRAW:1", withdraw);
        receipt("FACTORY_CANCEL:1:7", cancel);
        assertThat(service.requestScope(actor, 1, 3, key, request).version()).isEqualTo(4);
        assertThat(service.decideScope(actor, 1, 3, key, approve).version()).isEqualTo(4);
        assertThat(service.withdrawScope(actor, 1, 3, key, withdraw).version()).isEqualTo(4);
        assertThat(service.cancelRound(actor, 1, 7, 3, key, cancel).version()).isEqualTo(4);
        verifyNoInteractions(db);
    }

    private void receipt(String operation, Object input) {
        RepairReadRepository reads = (RepairReadRepository) ReflectionTestUtils.getField(service, "repairsRead");
        String hash = RepairFactoryPayloads.fingerprint(new ObjectMapper(), operation, 3, input);
        when(reads.lockedReceipt(5, operation, key))
                .thenReturn(new RepairReadRows.Receipt(1, hash, "{\"repairId\":\"1\",\"version\":4,\"assetVersion\":2,\"ownershipVersion\":1}"));
    }

    @Test
    void differentRepairCannotReuseScopeReceipt() {
        RepairReadRepository reads = (RepairReadRepository) ReflectionTestUtils.getField(service, "repairsRead");
        when(reads.lockedReceipt(5, "FACTORY_SCOPE_REQUEST:1", key))
                .thenReturn(new RepairReadRows.Receipt(2, "other", "{}"));
        reject("REPAIR_FACTORY_IDEMPOTENCY_CONFLICT", () -> service.requestScope(actor, 1, 3, key,
                new RepairFactoryInput.ScopeRequest(4, 8, 6, "需要返厂")));
    }
}
