package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.asset.AssetInventorySealPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.loss.InventoryLossPort;
import java.sql.Timestamp;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class SealEvaluationTest {
    private final InventorySealSourceRepository sources = mock(InventorySealSourceRepository.class);
    private final InventorySynchronizationService synchronization = mock(InventorySynchronizationService.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InventorySealService service = new InventorySealService(null, null, sources, null, new ObjectMapper(),
            null, mock(AssetInventoryReviewPort.class), mock(AssetInventorySealPort.class),
            mock(InventorySealEvidence.class), synchronization, Clock.systemUTC(), mock(InventoryLossPort.class));

    @BeforeEach
    void waitingReview() {
        when(task.id()).thenReturn(1L);
        when(task.taskStatus()).thenReturn("WAITING_REVIEW");
        when(task.expectedCount()).thenReturn(2L);
        when(synchronization.status(actor, 1, 1, 100)).thenReturn(page(1, 0, List.of()));
    }

    @Test
    void emptyRangeAndMissingLossProgressNeverPassPreflight() {
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(sources.missingReasonIds(1)).thenReturn(List.of(2L));
        assertThat(blockers()).extracting(SealViews.Blocker::code).containsExactly(
                "INVENTORY_SEAL_WAITING_REVIEW_REQUIRED", "INVENTORY_SEAL_PHYSICAL_MISSING_OPEN",
                "INVENTORY_SEAL_FROZEN_RANGE_MISMATCH");
    }

    @Test
    void mismatchedItemCountAndUnavailableAssetBothSurface() {
        when(sources.items(1)).thenReturn(List.of(mock(InventoryTaskRepository.Item.class)));
        assertThat(blockers()).extracting(SealViews.Blocker::code).containsExactly(
                "INVENTORY_SEAL_FROZEN_RANGE_MISMATCH", "INVENTORY_SEAL_ASSET_UNAVAILABLE");
    }

    @Test
    void incompleteSecondPageCannotBeTreatedAsFullySynchronized() {
        var person = new SealViews.SyncParticipant("1", "人员", true, "DECLARED", List.of());
        when(synchronization.status(actor, 1, 1, 100)).thenReturn(page(1, 2, List.of(person)));
        when(synchronization.status(actor, 1, 2, 100)).thenReturn(page(2, 2, List.of()));
        assertThatThrownBy(this::evaluate).isInstanceOf(IllegalStateException.class)
                .hasMessage("Inventory synchronization page incomplete");
        var second = new SealViews.SyncParticipant("2", "其他", false, "NO_DECLARATION", List.of());
        when(synchronization.status(actor, 1, 2, 100)).thenReturn(page(2, 2, List.of(second)));
        assertThat(evaluate()).extracting("synchronization").isEqualTo(List.of(person, second));
    }

    private SealViews.SynchronizationStatus page(int page, long total, List<SealViews.SyncParticipant> participants) {
        return new SealViews.SynchronizationStatus(participants, total, page, 100, 1, true);
    }

    private Object evaluate() {
        return ReflectionTestUtils.invokeMethod(service, "evaluate", actor, task);
    }

    private List<SealViews.Blocker> blockers() {
        return ReflectionTestUtils.invokeMethod(evaluate(), "blockers");
    }

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final InventorySealRepository reports = mock(InventorySealRepository.class);
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final AssetInventorySealPort dates = mock(AssetInventorySealPort.class);
    private final InventorySealService commands = new InventorySealService(db, reports, sources,
            mock(InventoryTaskRepository.class), new ObjectMapper(), actors, assets, dates,
            mock(InventorySealEvidence.class), synchronization, Clock.systemUTC(), mock(InventoryLossPort.class));

    private void administrator() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN)));
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        when(sources.task(1)).thenReturn(task);
    }

    @Test
    void sealValidatesTaskReasonAndIdempotencyBeforeWriting() {
        administrator();
        var input = new InventorySealInput(" a ", "a".repeat(64), null);
        var key = UUID.randomUUID();
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        assertThatThrownBy(() -> commands.seal(actor, 1, 0, key, input)).hasMessage("INVENTORY_SEAL_TASK_CHANGED");
        when(task.taskStatus()).thenReturn("WAITING_REVIEW");
        assertThatThrownBy(() -> commands.seal(actor, 1, 0, key, input)).hasMessage("INVENTORY_SEAL_REASON_REQUIRED");
        when(sources.receipt(1, 7, key)).thenReturn(new InventorySelectionRepository.Receipt("different", "{}"));
        assertThatThrownBy(() -> commands.seal(actor, 1, 0, key, input)).hasMessage("INVENTORY_SEAL_IDEMPOTENCY_CONFLICT");
        verifyNoInteractions(dates);
    }

    @Test
    void reportRequiresStoredHeaderAndKnownSection() {
        administrator();
        assertThatThrownBy(() -> commands.report(actor, 1)).hasMessage("INVENTORY_SEALED_REPORT_NOT_FOUND");
        var report = mock(InventorySealRepository.Report.class);
        when(report.snapshotJson()).thenReturn("{}");
        when(reports.report(1)).thenReturn(report);
        assertThatThrownBy(() -> commands.reportRows(actor, 1, "unknown", 1, 10))
                .hasMessage("INVENTORY_REPORT_SECTION_INVALID");
        Instant parsed = ReflectionTestUtils.invokeMethod(commands, "instant", Timestamp.from(Instant.EPOCH));
        assertThat(parsed).isEqualTo(Instant.EPOCH);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void waiverIsRequiredOnlyForUnsynchronizedParticipants(boolean synchronizedDevice) {
        administrator();
        var time = LocalDateTime.of(2026, 1, 1, 0, 0);
        when(task.expectedCount()).thenReturn(1L);
        when(task.publishedAt()).thenReturn(time);
        when(task.rangeJson()).thenReturn("{}");
        when(task.timezoneId()).thenReturn("UTC");
        var item = new InventoryTaskRepository.Item(2, 1, 3, 1, "{}", 5L, 0, 0, 0);
        when(sources.items(1)).thenReturn(List.of(item));
        when(dates.lock(List.of(3L))).thenReturn(true);
        when(assets.contexts(List.of(3L), time.toInstant(ZoneOffset.UTC)))
                .thenReturn(Map.of(3L, new AssetInventoryReviewPort.Context("{}", List.of())));
        when(sources.review(2, 0)).thenReturn(new InventorySelectionRepository.Review(
                2, 0, 1, null, "NOT_OBSERVED", null, 1, "未观察", "现场记录", 7, "admin", time, 1));
        var person = new SealViews.SyncParticipant("5", "员工", synchronizedDevice,
                synchronizedDevice ? "DECLARED" : "NO_DEVICE_DECLARATION", List.of());
        when(synchronization.status(actor, 1, 1, 100)).thenReturn(page(1, 1, List.of(person)));
        var preflight = commands.preflight(actor, 1);
        assertThat(preflight.canSealWithoutWaiver()).isEqualTo(synchronizedDevice);
        String waiver = synchronizedDevice ? null : "已核对现场记录，设备无法补传";
        var input = new InventorySealInput("任务结束", preflight.synchronizationDigest(), waiver);
        var result = commands.seal(actor, 1, 0, UUID.randomUUID(), input);
        assertThat(result.missingSynchronizationCount()).isEqualTo(synchronizedDevice ? 0 : 1);
        assertThat(result.notObservedCount()).isOne();
        verify(db).update(contains("INSERT INTO fams_inventory_sealed_report"), any(Object[].class));
    }
}
