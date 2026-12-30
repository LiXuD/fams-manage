package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class NormalReviewDetailTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final UUID key = UUID.randomUUID();
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final InventoryNormalReviewRepository reads = mock(InventoryNormalReviewRepository.class);
    private final InventoryReviewService service = new InventoryReviewService(db, tasks,
            mock(InventorySelectionRepository.class), reads, new ObjectMapper(), actors, assets, Clock.systemUTC());

    @BeforeEach
    void authorizedViewerOfCompletedTask() {
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN)));
        var task = mock(InventoryTaskRepository.Task.class);
        when(task.id()).thenReturn(1L);
        when(tasks.findTask(1, true)).thenReturn(task);
        var time = LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);
        when(task.rangeJson()).thenReturn("{}");
        when(task.publishedAt()).thenReturn(time);
        when(task.taskStatus()).thenReturn("COMPLETED");
        var item = new InventoryTaskRepository.Item(2, 1, 3, 4, "{}", null, 1, 1, 0);
        when(tasks.sharedReviewItems(1, 10, 0L)).thenReturn(List.of(item));
        var candidate = mock(InventoryNormalReviewRepository.Observation.class);
        when(candidate.outcome()).thenReturn("ACCEPTED");
        when(candidate.calibratedObservedAt()).thenReturn(time);
        when(candidate.factsJson()).thenReturn("{}");
        when(candidate.receiptJson()).thenReturn("{}");
        when(reads.candidate(2, 0)).thenReturn(candidate);
        when(db.queryForObject(contains("SELECT COUNT(*)"), eq(Long.class), eq(1L))).thenReturn(1L);
    }

    @Test
    void missingContextIsVisibleButNeverAcceptable() {
        var item = service.detail(actor, 1, 1, 10).items().getFirst();
        assertThat(item.blockedReason()).isEqualTo("INVENTORY_REVIEW_ASSET_UNAVAILABLE");
        assertThat(item.current()).isNull();
        assertThat(item.movementEvents()).isEmpty();
        assertThat(item.canAcceptNormal()).isFalse();
    }

    @Test
    void matchingSnapshotDoesNotReopenCompletedTask() {
        when(assets.contexts(List.of(3L), Instant.EPOCH))
                .thenReturn(Map.of(3L, new AssetInventoryReviewPort.Context("{}", List.of())));
        var item = service.detail(actor, 1, 1, 10).items().getFirst();
        assertThat(item.blockedReason()).isNull();
        assertThat(item.canAcceptNormal()).isFalse();
    }

    @Test
    void observationsMustBelongToRequestedTask() {
        assertThatThrownBy(() -> service.observations(actor, 1, 9L, 1, 10))
                .hasMessage("INVENTORY_ITEM_NOT_FOUND");
    }
}
