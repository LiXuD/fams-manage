package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.loss.InventoryLossPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ReadinessVisibilityTest {
    private final InventoryReadinessRepository reads = mock(InventoryReadinessRepository.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final InventoryReadinessRepository.ItemReadiness item = mock(InventoryReadinessRepository.ItemReadiness.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InventoryLossPort losses = mock(InventoryLossPort.class);
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final InventoryReadinessService service = new InventoryReadinessService(mock(JdbcTemplate.class),
            reads, tasks, mock(InventorySelectionRepository.class), new ObjectMapper(), actors, assets,
            Clock.systemUTC(), losses);

    @BeforeEach
    void missingItem() {
        when(actors.revalidateLocked(actor))
                .thenReturn(new RequisitionActorContext.Current(1, "admin", 2, 3, Set.of(Role.ASSET_ADMIN)));
        when(tasks.lockedReviewTask(1)).thenReturn(task);
        when(task.rangeJson()).thenReturn("{}");
        when(task.publishedAt()).thenReturn(LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC));
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(reads.items(1, 10, 0)).thenReturn(List.of(item));
        when(item.id()).thenReturn(2L);
        when(item.assetId()).thenReturn(3L);
        when(item.snapshotJson()).thenReturn("{}");
        when(reads.missingReasons(1, List.of(2L)))
                .thenReturn(List.of(new InventoryReadinessRepository.MissingReason(4, 2, 1, "not found")));
    }

    @Test
    void missingContextKeepsReasonOpenButPreventsBothActions() {
        var row = detail();
        assertThat(row.current()).isNull();
        assertThat(row.canRecord()).isFalse();
        assertThat(row.physicalMissingOpen()).isTrue();
        assertThat(row.missingLosses().getFirst().canSubmit()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"IN_PROGRESS,,0,true,true", "IN_PROGRESS,,1,false,true", "IN_PROGRESS,ACCEPTED,0,false,true",
            "WAITING_REVIEW,,0,false,true", "ENDED,,0,false,false"})
    void recordingAndRetryHaveDifferentStateRequirements(String state, String review, long raw,
            boolean record, boolean submit) {
        currentAsset();
        when(task.taskStatus()).thenReturn(state);
        when(item.reviewStatus()).thenReturn(review);
        when(item.validRawCount()).thenReturn(raw);
        var row = detail();
        assertThat(row.canRecord()).isEqualTo(record);
        assertThat(row.missingLosses().getFirst().canSubmit()).isEqualTo(submit);
    }

    @ParameterizedTest
    @CsvSource({"REJECTED,true,true", "CANCELLED,true,true", "SEARCHING,false,false", "VERIFYING,true,false"})
    void onlyTransferredLossResolvesTheMissingReason(String status, boolean open, boolean retry) {
        currentAsset();
        var progress = new InventoryLossPort.Progress("9", status, "7", LocalDate.EPOCH);
        when(losses.progress(List.of(4L))).thenReturn(Map.of(4L, progress));
        var row = detail();
        assertThat(row.physicalMissingOpen()).isEqualTo(open);
        assertThat(row.missingLosses().getFirst().canSubmit()).isEqualTo(retry);
    }

    private void currentAsset() {
        when(assets.contexts(List.of(3L), Instant.EPOCH))
                .thenReturn(Map.of(3L, new AssetInventoryReviewPort.Context("{}", List.of())));
    }

    private SelectionViews.ReadinessItem detail() {
        return service.detail(actor, 1, 1, 10).items().getFirst();
    }
}
