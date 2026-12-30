package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import com.fams.attachment.AttachmentFormat;
import com.fams.attachment.AttachmentIntake;
import com.fams.attachment.AttachmentRegistry;
import com.fams.attachment.AttachmentStorage;
import com.fams.attachment.MalwareScanner;
import com.fams.auth.RepairCostAccess;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class FactoryEvidenceBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RepairFactoryFactsRepository facts = mock(RepairFactoryFactsRepository.class);
    private final RepairFactoryHeaderRepository headers = mock(RepairFactoryHeaderRepository.class);
    private final RepairFactoryScopeRepository scopes = mock(RepairFactoryScopeRepository.class);
    private final RepairFactoryRoundRepository rounds = mock(RepairFactoryRoundRepository.class);
    private final RepairFactoryRoundRepository.Round round = mock(RepairFactoryRoundRepository.Round.class);
    private final RepairFactoryReplacementRepository replacements = mock(RepairFactoryReplacementRepository.class);
    private final RepairFactoryGuard guard = mock(RepairFactoryGuard.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final RepairCostAccess costs = mock(RepairCostAccess.class);
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    private final UUID key = UUID.randomUUID();
    private final RepairFactoryService service = new RepairFactoryService(costs, db, facts,
            mock(RepairReadRepository.class), null, headers, scopes, rounds, replacements, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC), actors, null, guard, beans.getBeanProvider(AttachmentEvidencePort.class),
            null, null, null);

    @BeforeEach
    void processing() {
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(current.id()).thenReturn(5L);
        when(costs.mayRead(current)).thenReturn(true);
        when(headers.lock(1)).thenReturn(new RepairFactoryHeaderRepository.Header(1, 2, 3, 4, 8,
                "WAREHOUSE_PROCESSING", 5L, "INTERNAL_OR_FACTORY", "{}", "UTC",
                LocalDateTime.ofInstant(NOW.minusSeconds(60), ZoneOffset.UTC)));
        when(headers.lockVersions(2, 1)).thenReturn(List.of(6L));
        when(rounds.lock(1, 7)).thenReturn(round);
        when(round.id()).thenReturn(7L);
        when(round.roundStatus()).thenReturn("DISPATCHED");
    }

    @Test
    void newScopeRequiresHandledRepairWithoutActiveRoundOrOutstandingReturn() {
        var approved = mock(RepairFactoryScopeRepository.Scope.class);
        when(scopes.lockLatest(1, "APPROVED")).thenReturn(approved);
        rejectScope();
        when(scopes.lockLatest(1, "APPROVED")).thenReturn(null);
        when(guard.active(1)).thenReturn(round);
        rejectScope();
        when(guard.active(1)).thenReturn(null);
        rejectScope();
        when(db.queryForList(contains("FROM fams_repair_physical_handling"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(1L));
        when(db.queryForList(contains("FROM fams_repair_return_handover"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(1L));
        rejectScope();
    }

    private void rejectScope() {
        var input = new RepairFactoryInput.ScopeRequest(4, 8, 6, "能力不足");
        reject("REPAIR_FACTORY_SCOPE_NOT_AVAILABLE", () -> service.requestScope(actor, 1, 3, key, input));
    }

    @Test
    void approvalRequiresCurrentScopeAndAdminRole() {
        var input = new RepairFactoryInput.ScopeDecision(9, 1, "APPROVE", "批准申请");
        reject("REPAIR_FACTORY_ADMIN_REQUIRED", () -> service.decideScope(actor, 1, 3, key, input));
        reject("REPAIR_FACTORY_SCOPE_RESULT_INVALID", () -> service.withdrawScope(actor, 1, 3, key, input));
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        conflict(input);
        var pending = mock(RepairFactoryScopeRepository.Scope.class);
        when(scopes.lockLatest(1, "PENDING")).thenReturn(pending);
        when(actor.miniToken()).thenReturn("mini");
        when(facts.latestNonConflictEventForShare(1)).thenReturn(
                new RepairReadRows.ConflictEvent("reviewer", LocalDateTime.ofInstant(NOW, ZoneOffset.UTC)));
        var stale = conflict(input);
        assertThat(stale.fields()).containsEntry("processedBy", "reviewer")
                .containsEntry("readOnlyUrl", "/api/v1/mini/repairs/1");
        when(pending.id()).thenReturn(9L);
        conflict(input);
        when(pending.version()).thenReturn(1L);
        var invalid = new RepairFactoryInput.ScopeDecision(9, 1, "WITHDRAW", "撤回申请");
        reject("REPAIR_FACTORY_SCOPE_RESULT_INVALID", () -> service.decideScope(actor, 1, 3, key, invalid));
    }

    private RepairConflict conflict(RepairFactoryInput.ScopeDecision input) {
        var error = assertThrows(RepairConflict.class, () -> service.decideScope(actor, 1, 3, key, input));
        assertThat(error).hasMessage("REPAIR_FACTORY_SCOPE_CHANGED");
        return error;
    }

    @Test
    void pendingCostPolicyIsVisibleOnlyToAuthorizedDecider() {
        var pending = mock(RepairFactoryScopeRepository.Scope.class);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(pending.costPolicy()).thenReturn("LIMITED");
        assertThat(mayDecide(false, pending, true)).isFalse();
        assertThat(mayDecide(true, null, true)).isFalse();
        assertThat(mayDecide(true, pending, false)).isFalse();
        assertThat(mayDecide(true, pending, true)).isTrue();
        when(pending.costPolicy()).thenReturn("NO_COST");
        assertThat(mayDecide(true, pending, false)).isTrue();
    }

    private boolean mayDecide(boolean processing, RepairFactoryScopeRepository.Scope pending, boolean allowed) {
        return Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(RepairFactoryService.class,
                "mayDecideScope", current, processing, pending, allowed));
    }

    @Test
    void moneyNeedsConfirmationCurrentRoundAndOriginalEvidence() {
        reject("REPAIR_FACTORY_COST_ASSESSMENT_REQUIRED", () -> cost(false, "1", List.of()));
        when(round.version()).thenReturn(2L);
        reject("REPAIR_FACTORY_ROUND_CHANGED", () -> cost(true, "1", List.of()));
        when(round.version()).thenReturn(0L);
        reject("REPAIR_FACTORY_COST_ORIGINAL_REQUIRED", () -> cost(true, "1", List.of()));
        reject("REPAIR_FACTORY_EVIDENCE_UNAVAILABLE", () -> cost(true, "0", List.of(key)));
        var port = mock(AttachmentEvidencePort.class);
        beans.addBean("evidence", port);
        reject("REPAIR_FACTORY_EVIDENCE_REQUIRED", () -> cost(true, "1", List.of(key, key)));
        reject("REPAIR_FACTORY_EVIDENCE_CHANGED", () -> cost(true, "1", List.of(key)));
        when(db.queryForList(contains("SELECT uploader_account_id"), eq(Long.class), any(Object[].class)))
                .thenReturn(List.of(5L));
        reject("REPAIR_FACTORY_EVIDENCE_CHANGED", () -> cost(true, "1", List.of(key)));
    }

    private void cost(boolean confirmed, String amount, List<UUID> attachments) {
        var input = new RepairFactoryInput.MoneyFact(0L, 4L, 8L, 6L, amount, attachments, "核对费用", confirmed);
        service.recordCost(actor, 1, 7, 3, key, input);
    }

    @ParameterizedTest
    @CsvSource({"REPLACEMENT,CLOSED,REPLACEMENT_PHASE_INVALID", "PARTS_CHANGE,DISPATCHED,PARTS_PHASE_INVALID",
            "RECEIPT,PENDING_DISPATCH,EVIDENCE_PHASE_INVALID", "OTHER,DISPATCHED,EVIDENCE_PHASE_INVALID",
            "FAULT,RECEIVED,EVIDENCE_PHASE_INVALID"})
    void evidencePurposeMustBeCompatibleWithRound(String purpose, String status, String error) {
        when(round.roundStatus()).thenReturn(status);
        var upload = mock(AttachmentIntake.QuarantinedAttachment.class);
        when(upload.scanResult()).thenReturn(MalwareScanner.Result.CLEAN);
        reject("REPAIR_FACTORY_" + error, () -> ReflectionTestUtils.invokeMethod(service,
                "requireEvidencePhase", purpose, 1L, round, upload));
    }

    @Test
    void onlyUndestroyedDispatchedRoundProvidesLossVersion() {
        assertThat(service.dispatchedLossScrapVersion(1, 7, 2)).isNull();
        when(db.queryForList(contains("FROM fams_repair_factory_round"), eq(Long.class), eq(1L), eq(7L), eq(2L)))
                .thenReturn(List.of(8L));
        when(replacements.lockDestroyedOriginal(1, 7)).thenReturn(true, false);
        assertThat(service.dispatchedLossScrapVersion(1, 7, 2)).isNull();
        assertThat(service.dispatchedLossScrapVersion(1, 7, 2)).isEqualTo(8);
    }

    @Test
    void partsObservationCannotPrecedeRecollectionOrFollowCurrentTime() {
        when(round.receivedAt()).thenReturn(NOW.minusSeconds(30));
        var later = LocalDateTime.ofInstant(NOW.minusSeconds(10), ZoneOffset.UTC);
        when(db.queryForList(contains("FROM fams_repair_return_recollection"), eq(LocalDateTime.class), eq(1L)))
                .thenReturn(List.of(later)).thenReturn(List.of(later.minusSeconds(30)));
        reject("REPAIR_FACTORY_PHYSICAL_TIME_INVALID", () -> parts(NOW.minusSeconds(20)));
        reject("REPAIR_FACTORY_PARTS_TIME_INVALID", () -> parts(NOW.plusMillis(1)));
        beans.addBean("port", mock(AttachmentEvidencePort.class));
        reject("REPAIR_FACTORY_EVIDENCE_REQUIRED", () -> parts(NOW));
    }

    private void parts(Instant observed) {
        var input = new RepairFactoryInput.PartsFact(0L, 4L, 8L, 6L, "部件", "旧", "新", "A", null,
                observed, List.of(), "现场复核更换前后的实物", true);
        ReflectionTestUtils.invokeMethod(service, "verifyPartObservation", round, 1L, input, current, 7L);
    }

    private void reject(String code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(RepairFailure.class).hasMessage(code);
    }

    @Test
    void unavailableStorageAndStaleRoundNeverRegisterEvidence() {
        var file = new AttachmentStorage.StoredFile(key, 1, "a".repeat(64));
        var upload = new AttachmentIntake.QuarantinedAttachment(file, AttachmentFormat.PNG, MalwareScanner.Result.CLEAN);
        reject("REPAIR_FACTORY_ROUND_CHANGED", () -> service.registerEvidence(actor, 1, 7, 3, 1, key,
                4, 8, 6, "FAULT", "file.png", upload));
        var offline = new RepairFactoryService(costs, db, facts, mock(RepairReadRepository.class), null,
                headers, scopes, rounds, replacements, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC),
                actors, null, guard, beans.getBeanProvider(AttachmentEvidencePort.class),
                beans.getBeanProvider(AttachmentRegistry.class), null, null);
        reject("REPAIR_FACTORY_EVIDENCE_UNAVAILABLE", () -> ReflectionTestUtils.invokeMethod(offline,
                "storeFactoryEvidence", 7L, 0L, current, "file.png", upload, 1L, "FAULT"));
    }

    @Test
    void roundReadWithoutEvidenceStorageAndReplyWithoutScopeRemainReadable() {
        when(round.expectedReturnDate()).thenReturn(LocalDate.of(2026, 1, 3));
        when(round.createdAt()).thenReturn(NOW);
        when(round.originalIdentityJson()).thenReturn("{}");
        assertThat(service.round(actor, 1, 7).files()).isEmpty();
        RepairViews.FactoryReply reply = ReflectionTestUtils.invokeMethod(
                service, "reply", headers.lock(1), null, null);
        assertThat(reply.scope()).isNull();
        assertThat(reply.round()).isNull();
    }
}
