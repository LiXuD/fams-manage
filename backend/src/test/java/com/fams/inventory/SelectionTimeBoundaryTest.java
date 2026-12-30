package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class SelectionTimeBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-12-01T08:00:00Z");
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final InventoryTaskRepository.Item item = mock(InventoryTaskRepository.Item.class);
    private final InventorySelectionRepository.Observation observation = mock(InventorySelectionRepository.Observation.class);
    private final RequisitionActorContext identities = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final InventorySelectionService service = new InventorySelectionService(mock(JdbcTemplate.class), tasks,
            mock(InventorySelectionRepository.class), new ObjectMapper(), identities, assets,
            Clock.fixed(NOW, ZoneOffset.UTC), null);

    @BeforeEach
    void opened() {
        when(task.publishedAt()).thenReturn(time(-60));
        when(observation.receivedAt()).thenReturn(time(-10));
        when(observation.outcome()).thenReturn("TIME_REVIEW");
    }

    @Test
    void verifiedTimeMustRespectPublicationReceiptAndServerClock() {
        invalid(null);
        invalid(NOW.minusSeconds(61));
        invalid(NOW.minusSeconds(30).plusNanos(1));
        invalid(NOW.minusSeconds(9));
        assertThatCode(() -> check(NOW.minusSeconds(60))).doesNotThrowAnyException();
        assertThatCode(() -> check(NOW.minusSeconds(10))).doesNotThrowAnyException();
        when(observation.receivedAt()).thenReturn(time(2));
        invalid(NOW.plusMillis(1));
        assertThatCode(() -> check(NOW)).doesNotThrowAnyException();
    }

    @Test
    void calibratedEvidenceCannotBeManuallyRetimed() {
        when(observation.outcome()).thenReturn("ACCEPTED");
        assertThatThrownBy(() -> check(NOW)).hasMessage("INVENTORY_SELECTION_RETIME_FORBIDDEN");
        invalid(null);
        when(observation.calibratedObservedAt()).thenReturn(time(-20));
        assertThatCode(() -> check(null)).doesNotThrowAnyException();
    }

    @Test
    void staleRoundTaskOrCardCannotReachSelection() {
        var admin = mock(RequisitionActorContext.Current.class);
        when(admin.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(identities.revalidateLocked(actor)).thenReturn(admin);
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        when(tasks.findTask(1, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(task.id()).thenReturn(1L);
        when(tasks.lockedItem(1, 2)).thenReturn(item);
        when(item.recheckGeneration()).thenReturn(1L);
        reject("INVENTORY_REVIEW_VERSION_CONFLICT");
        when(item.recheckGeneration()).thenReturn(0L);
        when(task.version()).thenReturn(1L);
        reject("INVENTORY_REVIEW_TASK_CHANGED");
        when(task.version()).thenReturn(0L);
        when(task.taskStatus()).thenReturn("CANCELLED");
        reject("INVENTORY_REVIEW_TASK_CHANGED");
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        reject("INVENTORY_REVIEW_ASSET_CHANGED");
        when(assets.matchesVersion(0, 0)).thenReturn(true);
        reject("INVENTORY_REVIEW_ASSET_UNAVAILABLE");
    }

    private void reject(String code) {
        assertThatThrownBy(() -> service.select(actor, 1, 2, 0, UUID.randomUUID(), input(null))).hasMessage(code);
    }

    private void invalid(Instant instant) {
        assertThatThrownBy(() -> check(instant)).hasMessage("INVENTORY_SELECTION_TIME_INVALID");
    }

    private void check(Instant instant) {
        ReflectionTestUtils.invokeMethod(service, "verifiedSelectionTime", observation, input(instant), task);
    }

    private InventorySelectionInput input(Instant instant) {
        return new InventorySelectionInput(3, 0, 0, 0, "a".repeat(64), instant, "核对时间", "已经核对校准时间和收件时间");
    }

    private LocalDateTime time(int offset) {
        return LocalDateTime.ofInstant(NOW.plusSeconds(offset), ZoneOffset.UTC);
    }
}
