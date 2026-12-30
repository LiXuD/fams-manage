package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.asset.AssetTransferPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.repair.InventoryRepairPort;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class RepairDecisionGuardTest {
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventorySelectionRepository selection = mock(InventorySelectionRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final InventoryRepairPort repairs = mock(InventoryRepairPort.class);
    private final InventoryDifferenceService service = new InventoryDifferenceService(mock(JdbcTemplate.class),
            tasks, selection, new ObjectMapper(), actors, assets, null, repairs, Clock.systemUTC());
    private final InventoryDifferenceInput.Subject ref = new InventoryDifferenceInput.Subject(1, "CONDITION", 0);
    private final UUID key = UUID.randomUUID();

    @BeforeEach
    void reviewable() {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        var task = mock(InventoryTaskRepository.Task.class);
        when(tasks.findTask(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("WAITING_REVIEW");
        when(task.id()).thenReturn(2L);
    }

    @Test
    void repairCannotMixDimensionsOrIncludeTransferTarget() {
        var other = new InventoryDifferenceInput.Subject(1, "LOCATION", 0);
        String code = "INVENTORY_REPAIR_CONDITION_REQUIRED";
        assertThatThrownBy(() -> decide(List.of(ref, other), null)).hasMessage(code);
        assertThatThrownBy(() -> decide(List.of(other), null)).hasMessage(code);
        var transfer = new AssetTransferPort.Target(null, "PERSONAL", 3L, 4L, null, 5, null);
        assertThatThrownBy(() -> decide(List.of(ref), transfer)).hasMessage(code);
        verifyNoInteractions(assets, repairs);
    }

    @Test
    void missingOrClosedConditionCannotOpenAnotherRepair() {
        reject("INVENTORY_REPAIR_CONDITION_NOT_FOUND");
        subject(null, "OPEN");
        reject("INVENTORY_REPAIR_CONDITION_NOT_FOUND");
        subject(3L, "CLOSED");
        var problem = assertThrows(InventoryReviewConflict.class, () -> decide(List.of(ref), null));
        assertThat(problem).hasMessage("INVENTORY_REVIEW_VERSION_CONFLICT");
        assertThat(problem.fields()).containsEntry("result", "CLOSED").doesNotContainKeys(
                "processedBy", "reviewer_username", "method", "processedAt", "reviewed_at");
        verifyNoInteractions(assets, repairs);
    }

    @Test
    void onlyCurrentDamageWithoutOngoingRepairCanBeSubmitted() {
        subject(3L, "PROCESSING");
        reject("INVENTORY_REPAIR_DAMAGE_REQUIRED");
        observation("EXPIRED", "DAMAGED");
        reject("INVENTORY_REPAIR_DAMAGE_REQUIRED");
        observation("ACCEPTED", "GOOD");
        reject("INVENTORY_REPAIR_DAMAGE_REQUIRED");
        observation("ACCEPTED", "DAMAGED");
        when(selection.lockedAssetId(2, 3)).thenReturn(4L);
        assertThatThrownBy(() -> decide(List.of(ref), null)).hasMessage("INVENTORY_REVIEW_ASSET_CHANGED");
        when(assets.matchesVersion(4, 1)).thenReturn(true);
        reject("INVENTORY_REPAIR_PROGRESS_REQUIRED");
        verifyNoInteractions(repairs);
    }

    private void subject(Long item, String status) {
        var subject = new InventorySelectionRepository.Subject(1, "CONDITION", 2, item, 0, status, null,
                null, null, null, null, null, 0);
        when(selection.lockedSubject(2, 1, "CONDITION")).thenReturn(subject);
    }

    private void observation(String outcome, String condition) {
        var facts = "{\"actual\":{\"condition\":\"" + condition + "\"}}";
        when(selection.repairObservation(2, 1)).thenReturn(
                new InventorySelectionRepository.RepairObservation(outcome, facts, null, "event"));
    }

    private void reject(String code) {
        assertThatThrownBy(() -> decide(List.of(ref), null)).isInstanceOf(InventoryFailure.class).hasMessage(code);
    }

    private void decide(List<InventoryDifferenceInput.Subject> refs, AssetTransferPort.Target target) {
        var decision = new InventoryDifferenceInput.Decision(refs, 1, "FORMAL_REPAIR", "实物损坏",
                "现场核对设备已无法正常启动", target, null);
        service.decide(actor, 2, 0, key, decision);
    }
}
