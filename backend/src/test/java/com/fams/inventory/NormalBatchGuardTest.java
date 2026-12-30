package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class NormalBatchGuardTest {
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventorySelectionRepository selections = mock(InventorySelectionRepository.class);
    private final InventoryNormalReviewRepository reads = mock(InventoryNormalReviewRepository.class);
    private final InventoryReviewService service = new InventoryReviewService(null, tasks, selections, reads,
            new ObjectMapper(), null, mock(AssetInventoryReviewPort.class), Clock.systemUTC());

    @Test
    void conflictsStayInInputOrderWithoutAcceptingAnyRow() {
        var task = mock(InventoryTaskRepository.Task.class);
        var item = mock(InventoryTaskRepository.Item.class);
        when(tasks.findLockedReviewItem(1, 2)).thenReturn(item);
        var rows = new ArrayList<>(List.of(new InventoryReviewInput.Item(1, 0, 0, 0),
                new InventoryReviewInput.Item(2, 1, 0, 0), new InventoryReviewInput.Item(2, 0, 1, 0),
                new InventoryReviewInput.Item(2, 0, 0, 0)));
        var results = new ArrayList<FindingViews.NormalBatchItem>();
        Integer accepted = ReflectionTestUtils.invokeMethod(service, "reviewItems", rows, 1L, results, task, null, null);
        assertThat(accepted).isZero();
        assertThat(results).extracting(FindingViews.NormalBatchItem::code).containsExactly("INVENTORY_ITEM_NOT_FOUND",
                "INVENTORY_REVIEW_VERSION_CONFLICT", "INVENTORY_REVIEW_VERSION_CONFLICT", "INVENTORY_REVIEW_ASSET_CHANGED");
    }

    @Test
    void acceptedObservationRequiresCalibratedTimeAndUnchangedPhysicalSnapshot() {
        var item = mock(InventoryTaskRepository.Item.class);
        when(item.snapshotJson()).thenReturn("{\"locationId\":1}");
        var candidate = mock(InventoryNormalReviewRepository.Observation.class);
        String required = "INVENTORY_REVIEW_OBSERVATION_REQUIRED";
        assertThat(problem(item, null, null)).isEqualTo(required);
        when(candidate.outcome()).thenReturn("EXPIRED");
        assertThat(problem(item, candidate, null)).isEqualTo(required);
        when(candidate.outcome()).thenReturn("ACCEPTED");
        assertThat(problem(item, candidate, null)).isEqualTo(required);
        when(candidate.calibratedObservedAt()).thenReturn(LocalDateTime.of(2026, 1, 1, 0, 0));
        assertThat(problem(item, candidate, null)).isEqualTo("INVENTORY_REVIEW_ASSET_UNAVAILABLE");
        var moved = new AssetInventoryReviewPort.Context("{\"locationId\":2}", List.of());
        assertThat(problem(item, candidate, moved)).isEqualTo("INVENTORY_REVIEW_PERIOD_MOVEMENT");
        var original = new AssetInventoryReviewPort.Context(item.snapshotJson(), List.of());
        when(reads.hasConflictingEvidence(0, 0, 0)).thenReturn(true);
        assertThat(problem(item, candidate, original)).isEqualTo("INVENTORY_REVIEW_EVIDENCE_CONFLICT");
    }

    private String problem(InventoryTaskRepository.Item item, InventoryNormalReviewRepository.Observation candidate,
            AssetInventoryReviewPort.Context context) {
        return ReflectionTestUtils.invokeMethod(service, "normalProblem", item, candidate, context);
    }

    @Test
    void staleTaskExplainsFirstWinningReviewOrOmitsMissingWinner() {
        var db = mock(JdbcTemplate.class);
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var task = mock(InventoryTaskRepository.Task.class);
        var key = UUID.randomUUID();
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "admin", 2, 3, Set.of(Role.ASSET_ADMIN)));
        when(tasks.findTask(1, true)).thenReturn(task);
        when(task.id()).thenReturn(1L);
        when(task.taskStatus()).thenReturn("COMPLETED");
        var reviews = new InventoryReviewService(db, tasks, selections, reads, new ObjectMapper(), actors,
                mock(AssetInventoryReviewPort.class), Clock.systemUTC());
        var entry = new InventoryReviewInput.Item(2, 0, 0, 0);
        var input = new InventoryReviewInput.NormalBatch(List.of(entry), "已核对");
        var first = assertThrows(InventoryReviewConflict.class, () -> reviews.acceptNormal(actor, 1, 0, key, input));
        assertThat(first.fields()).doesNotContainKey("processedBy");
        when(reads.reviewWinner(1, 2, 0)).thenReturn(new InventoryNormalReviewRepository.ReviewWinner(
                7, "reviewer", LocalDateTime.of(2026, 1, 1, 0, 0), "ACCEPTED", 3));
        var second = assertThrows(InventoryReviewConflict.class, () -> reviews.acceptNormal(actor, 1, 0, key, input));
        assertThat(second.fields()).containsEntry("processedBy", "reviewer").containsEntry("reviewVersion", "3");
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        var duplicate = new InventoryReviewInput.NormalBatch(List.of(entry, entry), "已核对");
        assertThatThrownBy(() -> reviews.acceptNormal(actor, 1, 0, key, duplicate))
                .hasMessage("INVENTORY_REVIEW_ITEM_DUPLICATE");
    }

    @Test
    void existingReviewCannotBeAcceptedAgainEvenIfVersionMatches() {
        var item = mock(InventoryTaskRepository.Item.class);
        when(tasks.findLockedReviewItem(1, 2)).thenReturn(item);
        when(selections.review(0, 0)).thenReturn(mock(InventorySelectionRepository.Review.class));
        var rows = new ArrayList<>(List.of(new InventoryReviewInput.Item(2, 0, 0, 0)));
        var outcomes = new ArrayList<FindingViews.NormalBatchItem>();
        Integer accepted = ReflectionTestUtils.invokeMethod(service, "reviewItems", rows, 1L, outcomes, null, null, null);
        assertThat(accepted).isZero();
        assertThat(outcomes.getFirst().code()).isEqualTo("INVENTORY_REVIEW_VERSION_CONFLICT");
    }
}
