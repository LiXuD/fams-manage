package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.repair.InventoryRepairPort;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class LateDamageGuardTest {
    private static final LocalDateTime TIME = LocalDateTime.of(2026, 1, 1, 12, 0);
    private final InventoryLateRepository late = mock(InventoryLateRepository.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final UUID key = UUID.randomUUID();
    private final InventoryLateDamageService service = new InventoryLateDamageService(mock(JdbcTemplate.class),
            late, tasks, new ObjectMapper(), actors, assets, null, Clock.systemUTC());

    @BeforeEach
    void terminalTask() {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.id()).thenReturn(2L);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(tasks.findTask(1, true)).thenReturn(task);
        when(task.id()).thenReturn(1L);
        when(task.taskStatus()).thenReturn("COMPLETED");
        String facts = "{\"actual\":{\"condition\":\"DAMAGED\"}}";
        String snapshot = "{\"assetId\":\"3\",\"facts\":" + facts + "}";
        when(late.damageOrigin(1, 4)).thenReturn(new InventoryLateRepository.DamageOrigin(
                snapshot, InventoryFingerprint.hash(snapshot), "event", 5L, TIME, facts, "LATE_REVIEW"));
        when(late.sharedAssetId(1, 5)).thenReturn(3L);
    }

    @ParameterizedTest
    @CsvSource({",复核原因,0123456789", "UNKNOWN,复核原因,0123456789", "LINK_REPAIR,短,0123456789",
            "FORMAL_REPAIR,复核原因,短"})
    void incompleteDecisionDoesNotStartRepair(String method, String reason, String evidence) {
        state("OPEN");
        assertThatThrownBy(() -> decide(method, reason, evidence)).isInstanceOf(InventoryFailure.class)
                .hasMessage("INVENTORY_LATE_DAMAGE_INPUT_INVALID");
        verifyNoInteractions(assets);
    }

    @Test
    void closedOrOngoingDamageCannotBeOpenedAgain() {
        assertThatThrownBy(this::link).hasMessage("INVENTORY_LATE_DAMAGE_NOT_REQUIRED");
        state("PROCESSING");
        assertThatThrownBy(this::link).hasMessage("INVENTORY_REPAIR_PROGRESS_REQUIRED");
        state("CLOSED");
        assertThatThrownBy(this::link).hasMessage("INVENTORY_LATE_DAMAGE_VERSION_CONFLICT");
        verifyNoInteractions(assets);
    }

    @Test
    void duplicateKeyConflictIncludesReadOnlyLinkAndPriorDecision() {
        when(actor.miniToken()).thenReturn("mini");
        when(late.receipt(1, 2, "LATE_DAMAGE_REPAIR", key))
                .thenReturn(new InventorySelectionRepository.Receipt("other", "{}"));
        when(late.latestDamageDecision(4)).thenReturn(new InventoryLateRepository.DamageDecision(
                4, 0, 1, "FORMAL_REPAIR", "CLOSED", 7, "COMPLETED", 3L, "已处理", "现场凭证", 2, "admin", TIME));
        var conflict = assertThrows(InventoryReviewConflict.class, this::link);
        assertThat(conflict).hasMessage("INVENTORY_LATE_DAMAGE_IDEMPOTENCY_CONFLICT");
        assertThat(conflict.fields()).containsEntry("result", "CLOSED").containsEntry("processedBy", "admin")
                .containsEntry("readOnlyUrl", "/api/v1/mini/inventory-late/tasks/1/observations/4/damage-repair");
    }

    @Test
    void requireTerminalTaskBeforeAccessingEvidence() {
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        assertThatThrownBy(this::link).hasMessage("INVENTORY_LATE_TERMINAL_TASK_REQUIRED");
        when(tasks.findTask(1, true)).thenReturn(null);
        assertThatThrownBy(this::link).hasMessage("INVENTORY_REVIEW_TASK_NOT_FOUND");
    }

    private void state(String status) {
        when(late.damage(4, true)).thenReturn(new InventoryLateRepository.Damage(4, 0, status, null, null, TIME, TIME));
    }

    private void link() {
        decide("LINK_REPAIR", "复核原因", "0123456789");
    }

    private void decide(String method, String reason, String evidence) {
        service.decide(actor, 1, 4, 0, key, new InventoryLateDamageInput(method, 1, reason, evidence, null));
    }

    @Test
    void absentAssetContextDoesNotInventLiveData() {
        state("OPEN");
        assertThat(service.detail(actor, 1, 4, 1, 10).currentAsset()).isNull();
        var origin = mock(InventoryLateRepository.DamageOrigin.class);
        when(origin.snapshotJson()).thenReturn("{\"assetId\":\"0\"}");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "asset", origin))
                .hasMessage("INVENTORY_LATE_DAMAGE_ASSET_REQUIRED");
    }

    @Test
    void staleDamageWriteCannotAppendDecisionHistory() {
        var damage = new InventoryLateRepository.Damage(4, 0, "OPEN", null, null, TIME, TIME);
        var link = new InventoryRepairPort.Link("8", "3", 1, "WAREHOUSE_PROCESSING");
        var input = new InventoryLateDamageInput("LINK_REPAIR", 1, "复核原因", "0123456789", null);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "saveDecision",
                actors.revalidateLocked(actor), damage, input, link, "PROCESSING", Timestamp.valueOf(TIME)))
                .hasMessage("INVENTORY_LATE_DAMAGE_WRITE_CONFLICT");
    }
}
