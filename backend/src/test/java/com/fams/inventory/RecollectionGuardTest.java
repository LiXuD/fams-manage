package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class RecollectionGuardTest {
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final InventoryNormalReviewRepository reads = mock(InventoryNormalReviewRepository.class);
    private final InventorySelectionRepository selection = mock(InventorySelectionRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final UUID key = UUID.randomUUID();
    private final InventoryFindingService service = new InventoryFindingService(mock(JdbcTemplate.class), tasks,
            reads, selection, null, new ObjectMapper(), actors, null, null, null, Clock.systemUTC());

    @BeforeEach
    void prepare() {
        var current = mock(RequisitionActorContext.Current.class);
        when(actor.requestId()).thenReturn(key);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(task.id()).thenReturn(1L);
        when(tasks.findTask(1, true)).thenReturn(task);
    }

    @Test
    void onlyPreparedTimeReviewCanBeRecollected() {
        assertThatThrownBy(this::recollect).hasMessage("INVENTORY_FINDING_NOT_FOUND");
        var observation = mock(InventoryNormalReviewRepository.Observation.class);
        when(reads.findingObservation(1, 2, false)).thenReturn(observation);
        when(observation.outcome()).thenReturn("FINDING");
        assertThatThrownBy(this::recollect).hasMessage("INVENTORY_FINDING_TIME_REQUIRED");
        when(observation.outcome()).thenReturn("TIME_REVIEW");
        assertThatThrownBy(this::recollect).hasMessage("INVENTORY_FINDING_PREPARATION_REQUIRED");
    }

    @Test
    void staleTaskOrSubjectReturnsReviewerAndReadOnlyContext() {
        var observation = mock(InventoryNormalReviewRepository.Observation.class);
        when(reads.findingObservation(1, 2, false)).thenReturn(observation);
        when(observation.outcome()).thenReturn("TIME_REVIEW");
        var subject = mock(InventorySelectionRepository.Subject.class);
        when(selection.findingSubject(2, "TIME", true)).thenReturn(subject);
        when(subject.reviewerUsername()).thenReturn("reviewer");
        when(subject.reviewedAt()).thenReturn(LocalDateTime.of(2026, 1, 1, 0, 0));
        when(subject.subjectStatus()).thenReturn("CLOSED");
        var failure = assertThrows(InventoryReviewConflict.class, this::recollect);
        assertThat(failure).hasMessage("INVENTORY_REVIEW_VERSION_CONFLICT");
        assertThat(failure.fields()).containsEntry("processedBy", "reviewer").containsKeys("processedAt", "readOnlyUrl");
        when(subject.subjectStatus()).thenReturn("OPEN");
        when(subject.version()).thenReturn(2L);
        assertThatThrownBy(this::recollect).hasMessage("INVENTORY_REVIEW_VERSION_CONFLICT");
        when(task.taskStatus()).thenReturn("COMPLETED");
        assertThatThrownBy(this::recollect).hasMessage("INVENTORY_REVIEW_TASK_CHANGED");
    }

    private void recollect() {
        var input = new InventoryFindingInput.Recollection(0, 3, "已复核", "已复查盘点的所有时间凭证");
        service.recollect(actor, 1, 2, 0, key, input);
    }
}
