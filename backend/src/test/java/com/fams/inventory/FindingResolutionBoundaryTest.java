package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReadPort;
import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.inbound.InventoryInboundPort;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class FindingResolutionBoundaryTest {
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final AssetInventoryReadPort cards = mock(AssetInventoryReadPort.class);
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final InventoryInboundPort inbounds = mock(InventoryInboundPort.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InventoryFindingService service = new InventoryFindingService(null, tasks, null, null,
            null, new ObjectMapper(), actors, assets, cards, inbounds, Clock.systemUTC());

    @Test
    void targetsUseReceiptWhenPresentAndOtherwiseRequireCurrentCard() {
        var admin = mock(RequisitionActorContext.Current.class);
        when(actors.revalidateLocked(actor)).thenReturn(admin);
        when(admin.has(Role.ASSET_ADMIN)).thenReturn(true);
        var task = mock(InventoryTaskRepository.Task.class);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(tasks.findTask(1, true)).thenReturn(task);
        assertThat(service.targets(actor, 1, " A01 ", " R01 ").items()).isEmpty();
        when(inbounds.find(actor, "R01", "A01")).thenReturn(
                new InventoryInboundPort.Context("2", 3, "ACCEPTED", "4", "A01", 1, "ACTIVE", "ACCEPTED", true));
        assertThat(service.targets(actor, 1, " A01 ", " R01 ").items()).hasSize(1);
        assertThat(service.targets(actor, 1, "A01", " ").items()).isEmpty();
        when(cards.identify("CODE", "A01")).thenReturn(
                List.of(new AssetInventoryReadPort.Identification("4", "A01", "设备", null, null)));
        assertThat(service.targets(actor, 1, "A01", null).items()).isEmpty();
        when(cards.currentSnapshot(4)).thenReturn("{\"assetCode\":\"A01\",\"name\":\"设备\",\"version\":1}");
        assertThat(service.targets(actor, 1, "A01", null).items()).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"NON_ENTERPRISE,1,,", "NON_ENTERPRISE,,2,", "NON_ENTERPRISE,,,3",
            "DUPLICATE_ASSET,,,3", "DUPLICATE_ASSET,1,2,3", "DUPLICATE_ASSET,1,,"})
    void resolutionCannotMixReferenceKinds(String method, Long asset, Long receipt, Long version) {
        var decision = new InventoryFindingInput.Decision(1, method, asset, receipt, version, "核对结果", "已逐项核对原始盘点记录");
        assertThatThrownBy(() -> resolve(decision, null)).isInstanceOf(InventoryFailure.class)
                .hasMessage("INVENTORY_FINDING_TARGET_INVALID");
    }

    @Test
    void currentVersionWithoutReadableCardCannotCloseAsDuplicate() {
        var input = new InventoryFindingInput.Decision(1, "DUPLICATE_ASSET", 1L, null, 3L, "复核", "记录");
        when(assets.matchesVersion(1, 3)).thenReturn(true);
        assertThatThrownBy(() -> resolve(input, null)).hasMessage("INVENTORY_REVIEW_ASSET_CHANGED");
    }

    @Test
    void refreshRequiresExactlyTheExistingInboundLink() {
        var input = new InventoryFindingInput.Decision(1, "REFRESH_INBOUND", 1L, 2L, 3L, "复核", "记录");
        var wrongKind = new InventoryFindingRepository.Link("OTHER", 1, 2L);
        var wrongAsset = new InventoryFindingRepository.Link("FORMAL_INBOUND", 9, 2L);
        var wrongReceipt = new InventoryFindingRepository.Link("FORMAL_INBOUND", 1, 9L);
        for (var previous : new InventoryFindingRepository.Link[] {null, wrongKind, wrongAsset, wrongReceipt}) {
            assertThatThrownBy(() -> resolve(input, previous)).hasMessage("INVENTORY_FINDING_LINK_REQUIRED");
        }
    }

    private void resolve(InventoryFindingInput.Decision input, InventoryFindingRepository.Link previous) {
        ReflectionTestUtils.invokeMethod(service, "resolveFinding", input, previous, actor, 5L);
    }
}
