package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RecheckContinuityTest {
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryLateRepository late = mock(InventoryLateRepository.class);
    private final InventoryLateService service = new InventoryLateService(null, late, tasks,
            new ObjectMapper(), null, null, null, Clock.systemUTC());

    @Test
    void replacingRequiresOpenLinkToATerminalRecheck() {
        String replace = "REPLACE_RECHECK";
        String code = "INVENTORY_LATE_RECHECK_REPLACEMENT_REFUSED";
        assertThatThrownBy(() -> transition("LINK_RECHECK", false, null, null))
                .hasMessage("INVENTORY_LATE_RECHECK_INPUT_REQUIRED");
        var draft = mock(InventoryInput.Draft.class);
        assertThatThrownBy(() -> transition(replace, false, null, draft)).hasMessage(code);
        assertThatThrownBy(() -> transition(replace, true, null, draft)).hasMessage(code);
        assertThatThrownBy(() -> transition(replace, true, 2L, draft)).hasMessage("INVENTORY_LATE_RECHECK_NOT_FOUND");
        var task = mock(InventoryTaskRepository.Task.class);
        when(tasks.findTask(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        assertThatThrownBy(() -> transition(replace, true, 2L, draft)).hasMessage(code);
        when(task.taskStatus()).thenReturn("CANCELLED");
        assertThatCode(() -> transition(replace, true, 2L, draft)).doesNotThrowAnyException();
        assertThatThrownBy(() -> transition("LINK_RECHECK", true, 2L, draft))
                .hasMessage("INVENTORY_LATE_FOLLOWUP_ALREADY_OPEN");
    }

    private void transition(String method, boolean open, Long linked, InventoryInput.Draft draft) {
        var input = new InventoryLateInput(method, "核对结果", "复核证据", draft);
        ReflectionTestUtils.invokeMethod(service, "requireRecheckTransition", input, open, linked);
    }

    @Test
    void completedRecheckNeedsAcceptedEvidenceForOriginalAsset() {
        var task = mock(InventoryTaskRepository.Task.class);
        when(tasks.findTask(2, true)).thenReturn(task);
        when(task.taskStatus()).thenReturn("COMPLETED");
        var row = mock(InventoryLateRepository.LateCase.class);
        Runnable confirm = () -> ReflectionTestUtils.invokeMethod(service, "requireCompletedRecheck", row, 2L);
        for (String snapshot : new String[] {"{}", "{\"assetId\":null}", "{\"assetId\":\" \"}"}) {
            when(row.snapshotJson()).thenReturn(snapshot);
            assertThatThrownBy(confirm::run).hasMessage("INVENTORY_LATE_FINDING_FOLLOWUP_REQUIRED");
        }
        when(row.snapshotJson()).thenReturn("{\"assetId\":\"3\"}");
        when(late.sealedItem(2, 0, 3)).thenReturn(null, "{}", "{\"review\":{\"review_status\":\"ACCEPTED\"}}");
        assertThatThrownBy(confirm::run).hasMessage("INVENTORY_LATE_RECHECK_ACCEPTED_ASSET_REQUIRED");
        assertThatThrownBy(confirm::run).hasMessage("INVENTORY_LATE_RECHECK_ACCEPTED_ASSET_REQUIRED");
        assertThatCode(confirm::run).doesNotThrowAnyException();
    }

    @Test
    void waiverMustBeJustifiedAndOnlyAppliesToMissingDeclarations() {
        assertThat(waiver(0, null)).isEmpty();
        assertThatThrownBy(() -> waiver(1, " 123456789 ")).hasMessage("INVENTORY_SEAL_SYNCHRONIZATION_REQUIRED");
        assertThat(waiver(1, " 1234567890 ")).isEqualTo("1234567890");
        assertThatThrownBy(() -> waiver(0, "1234567890")).hasMessage("INVENTORY_SEAL_UNNECESSARY_WAIVER");
    }

    private String waiver(long missing, String reason) {
        return ReflectionTestUtils.invokeMethod(InventorySealService.class, "synchronizationWaiver", missing, reason);
    }
}
