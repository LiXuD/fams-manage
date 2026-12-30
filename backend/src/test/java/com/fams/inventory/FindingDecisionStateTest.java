package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class FindingDecisionStateTest {
    private final UUID key = UUID.randomUUID();
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current admin = new RequisitionActorContext.Current(
            2, "admin", 3, 4, Set.of(Role.ASSET_ADMIN));
    private final InventorySelectionRepository selection = mock(InventorySelectionRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);

    @Test
    void findingCannotReplaceClosedOrInProgressInboundDecision() {
        var tasks = mock(InventoryTaskRepository.class);
        var identities = mock(RequisitionActorContext.class);
        var task = mock(InventoryTaskRepository.Task.class);
        var reads = mock(InventoryNormalReviewRepository.class);
        var findings = mock(InventoryFindingRepository.class);
        when(actor.requestId()).thenReturn(key);
        when(identities.revalidateLocked(actor)).thenReturn(admin);
        when(tasks.findTask(1, true)).thenReturn(task);
        when(task.id()).thenReturn(1L);
        when(task.taskStatus()).thenReturn("COMPLETED");
        var observation = mock(InventoryNormalReviewRepository.Observation.class);
        when(reads.findingObservation(1, 2, false)).thenReturn(observation);
        var service = new InventoryFindingService(db, tasks, reads, selection, findings, new ObjectMapper(),
                identities, null, null, null, Clock.systemUTC());
        var decision = new InventoryFindingInput.Decision(0, "NON_ENTERPRISE", null, null, null, "非本单位", "逐项核对确认非本单位资产");
        Runnable submit = () -> service.decide(actor, 1, 2, 0, key, decision);
        assertThatThrownBy(submit::run).hasMessage("INVENTORY_FINDING_PREPARATION_REQUIRED");
        when(selection.findingSubject(2, "FINDING", true)).thenReturn(subject("OPEN", 0));
        assertThatThrownBy(submit::run).hasMessage("INVENTORY_REVIEW_TASK_CHANGED");
        when(task.taskStatus()).thenReturn("WAITING_REVIEW");
        when(selection.findingSubject(2, "FINDING", true)).thenReturn(subject("OPEN", 1), subject("TRANSFERRED", 0),
                subject("PROCESSING", 0));
        assertThatThrownBy(submit::run).hasMessage("INVENTORY_REVIEW_VERSION_CONFLICT");
        var conflict = assertThrows(InventoryReviewConflict.class, submit::run);
        assertThat(conflict.fields()).containsEntry("result", "TRANSFERRED");
        when(findings.lockedLatestLink(2)).thenReturn(new InventoryFindingRepository.Link("FORMAL_INBOUND", 3, 4L));
        assertThatThrownBy(submit::run).hasMessage("INVENTORY_FINDING_PROGRESS_REQUIRED");
    }

    @Test
    void closingEvidencePreservesTransferredAndLinkedSubjects() {
        var service = new InventorySelectionService(db, null, selection, new ObjectMapper(), null, null,
                Clock.systemUTC(), null);
        var input = new InventoryEvidenceInput.Decision(2, 0, 1, 0, "a".repeat(64), "REJECT_EVIDENCE",
                List.of(), "复核结果", "逐项核对确认现场证据有误");
        var terminal = List.of(subject("CLOSED", 1), subject("TRANSFERRED", 1));
        Integer count = ReflectionTestUtils.invokeMethod(service, "closeSubjects", admin, 1L, terminal, input, false);
        assertThat(count).isZero();
        when(selection.hasLinks(2, "FINDING")).thenReturn(true);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "closeSubjects",
                admin, 1L, List.of(subject("PROCESSING", 1)), input, false))
                .hasMessage("INVENTORY_REVIEW_LINKED_EVIDENCE_REQUIRED");
        verifyNoInteractions(db);
    }

    private InventorySelectionRepository.Subject subject(String status, long version) {
        return new InventorySelectionRepository.Subject(2, "FINDING", 1, null, 0, status, "NOTE", null, null,
                2L, "admin", LocalDateTime.of(2026, 1, 1, 0, 0), version);
    }

    @Test
    void findingCanBeViewedBeforePreparationButCannotUseTimeOnlyActions() {
        var tasks = mock(InventoryTaskRepository.class);
        var identities = mock(RequisitionActorContext.class);
        var task = mock(InventoryTaskRepository.Task.class);
        var reads = mock(InventoryNormalReviewRepository.class);
        var findings = mock(InventoryFindingRepository.class);
        when(actor.requestId()).thenReturn(key);
        when(identities.revalidateLocked(actor)).thenReturn(admin);
        when(tasks.findTask(1, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("WAITING_REVIEW");
        var observation = mock(InventoryNormalReviewRepository.Observation.class);
        when(observation.factsJson()).thenReturn("{}");
        when(observation.receiptJson()).thenReturn("{}");
        when(observation.outcome()).thenReturn("FINDING_REVIEW");
        when(reads.findingObservation(1, 2, false)).thenReturn(observation);
        var service = new InventoryFindingService(db, tasks, reads, selection, findings, new ObjectMapper(),
                identities, null, null, null, Clock.systemUTC());
        assertThat(service.detail(actor, 1, 2).subject()).isEqualTo(FindingViews.noSubject());
        when(selection.findingSubject(2, "FINDING", false)).thenReturn(subject("OPEN", 0));
        assertThat(service.detail(actor, 1, 2).subject()).isNotEqualTo(FindingViews.noSubject());
        assertThatThrownBy(() -> service.recollectionTargets(actor, 1, 2, 1, 10))
                .hasMessage("INVENTORY_FINDING_TIME_REQUIRED");
        var pending = new InventorySelectionRepository.Subject(2, "FINDING", 1, null, 0,
                "PROCESSING", null, null, null, null, null, null, 0);
        when(selection.findingSubject(2, "FINDING", true)).thenReturn(pending);
        var decision = new InventoryFindingInput.Decision(0, "UNKNOWN", null, null, null, "复核原因", "逐项核对现场发现的资产");
        assertThatThrownBy(() -> service.decide(actor, 1, 2, 0, key, decision)).isInstanceOf(InventoryFailure.class);
        var conflict = assertThrows(InventoryReviewConflict.class, () -> ReflectionTestUtils.invokeMethod(
                service, "reject", actor, admin, task, "INVENTORY_REVIEW_VERSION_CONFLICT", pending));
        assertThat(conflict.fields()).doesNotContainKey("processedBy");
    }

    @Test
    void processingSubjectWithoutBusinessLinkCanBeClosed() {
        var service = new InventorySelectionService(db, null, selection, new ObjectMapper(), null, null,
                Clock.systemUTC(), null);
        var input = new InventoryEvidenceInput.Decision(2, 0, 1, 0, "a".repeat(64), "REJECT_EVIDENCE",
                List.of(), "复核结果", "逐项核对确认现场证据有误");
        Integer count = ReflectionTestUtils.invokeMethod(service, "closeSubjects", admin, 1L,
                List.of(subject("PROCESSING", 0)), input, false);
        assertThat(count).isOne();
    }
}
