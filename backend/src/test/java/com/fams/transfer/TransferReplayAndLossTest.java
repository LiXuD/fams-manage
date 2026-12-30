package com.fams.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetHandoverPort;
import com.fams.asset.AssetTransferPort;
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
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class TransferReplayAndLossTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final TransferReadRepository reads = mock(TransferReadRepository.class);
    private final RequisitionActorContext identities = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final AssetTransferPort assets = mock(AssetTransferPort.class);
    private final AssetHandoverPort handover = mock(AssetHandoverPort.class);
    private final ObjectMapper json = new ObjectMapper();
    private final TransferService service = new TransferService(db, reads, json, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
            identities, assets, handover);
    private final TransferReadRepository.Summary request = mock(TransferReadRepository.Summary.class);
    private final TransferReadRepository.Item item = mock(TransferReadRepository.Item.class);
    private final AssetTransferPort.Target target = new AssetTransferPort.Target(7L, "PERSONAL", 7L, 8L,
            null, 9, AssetTransferPort.ReferenceVersions.fromWire(Map.of("location", 1L)));

    @BeforeEach
    void configured() {
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        role(Role.WAREHOUSE_OPERATOR);
        when(reads.lockedRequest(1)).thenReturn(request);
        when(request.creatorAccountId()).thenReturn(3L);
        when(request.processorAccountId()).thenReturn(3L);
        when(request.approvedVersion()).thenReturn(1L);
        when(request.requestStatus()).thenReturn("PROCESSING");
        when(reads.lockedItem(2)).thenReturn(item);
        when(item.requestId()).thenReturn(1L);
        when(item.id()).thenReturn(2L);
        when(item.assetId()).thenReturn(4L);
        when(item.parameterSnapshotJson()).thenReturn("{}");
    }

    @Test
    void expiredRoleOrProcessorCannotUseOtherwiseValidReplay() {
        var decision = new TransferController.Decision(true, "核实通过");
        var physical = new TransferController.Physical("A", "现场", "已核验", 0, null, null, false);
        replay("decision", "decision:1:0", decision);
        replay("deliver", "deliver:1:2:0", physical);
        assertThatThrownBy(() -> service.decide(actor, 1, 0, "key", decision)).isInstanceOf(TransferFailure.class);
        assertThat(service.physical(actor, 1, 2, 0, "key", "deliver", physical).id()).isEqualTo("1");
        when(request.processorAccountId()).thenReturn(9L);
        assertThatThrownBy(() -> service.physical(actor, 1, 2, 0, "key", "deliver", physical))
                .hasMessage("TRANSFER_NOT_PROCESSOR");
        role(Role.ASSET_ADMIN);
        assertThat(service.decide(actor, 1, 0, "key", decision).id()).isEqualTo("1");
        verifyNoInteractions(db, assets, handover);
    }

    @Test
    void resubmissionOnlyAppliesToOneLossSourcedItem() {
        assertThatThrownBy(() -> service.action(actor, 1, 0, "key", "other")).hasMessage("TRANSFER_ACTION_INVALID");
        when(request.requestStatus()).thenReturn("CANCELLED");
        assertThatThrownBy(() -> service.action(actor, 1, 0, "key", "submit")).hasMessage("TRANSFER_STATE_CHANGED");
        when(reads.lockedItems(1)).thenReturn(List.of(item));
        assertThatThrownBy(() -> service.action(actor, 1, 0, "key", "submit")).hasMessage("TRANSFER_STATE_CHANGED");
        verifyNoInteractions(db, assets);
    }

    @Test
    void losingLossLockPreventsSubmission() {
        source();
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(1L);
        when(reads.parameterSnapshot(5L)).thenReturn("{}");
        when(reads.lockedItems(1)).thenReturn(List.of(item));
        var loss = new LossTransferPort.Source(10, 11, 12);
        assertThatThrownBy(() -> service.createFromLoss(actor, 4, 0, target, "找回调拨", loss))
                .isInstanceOf(TransferFailure.class).hasMessage("TRANSFER_LOCK_CHANGED");
        verify(db).update(startsWith("UPDATE fams_asset_business_lock"), any(Object[].class));
        verify(db, never()).update(startsWith("INSERT INTO fams_todo"), any(Object[].class));
    }

    @Test
    void changedScopeStopsProxyBeforePhysicalVerification() {
        source();
        when(item.sourceSnapshotJson()).thenReturn("{}");
        when(item.targetSnapshotJson()).thenReturn(json.writeValueAsString(target));
        when(item.itemStatus()).thenReturn("DELIVERED");
        when(item.receiptRequired()).thenReturn(true);
        when(item.receiverEmployeeId()).thenReturn(8L);
        when(reads.lockedAssetIds(item)).thenReturn(List.of(4L));
        var prior = service.proxySnapshot(actor, 1, 2, true);
        when(item.version()).thenReturn(1L);
        assertThatThrownBy(() -> service.proxyReceipt(actor, 1, 2, prior, "A", 5))
                .isInstanceOf(TransferFailure.class).hasMessage("PROXY_RECEIPT_SCOPE_CHANGED");
        verifyNoInteractions(db, handover);
    }

    @Test
    void staleOwnershipCannotDeclareCurrentProcessorUnavailable() {
        var input = new TransferController.Unavailability(9L, "无法继续");
        assertThatThrownBy(() -> service.declareUnavailable(actor, 1, 0, "key", input))
                .hasMessage("TRANSFER_OWNERSHIP_CHANGED");
        verifyNoInteractions(db);
    }

    private void source() {
        var source = new AssetTransferPort.Snapshot(4L, 0, "A", "设备", 7L, "PERSONAL", 7L, 6L,
                null, null, 9L, "IN_USE", "NORMAL", "ACTIVE", 5L);
        when(assets.snapshot(4, 0)).thenReturn(source);
        when(assets.validateTarget(eq(source), any())).thenReturn(
                new AssetTransferPort.Custody(7L, "PERSONAL", 7L, 8L, null, null, 9L));
    }

    private void role(Role role) {
        when(identities.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(
                3, "operator", 4, 7, Set.of(role)));
    }

    private void replay(String operation, String prefix, Object payload) {
        String hash = ReflectionTestUtils.invokeMethod(service, "digest", prefix, payload);
        var expires = LocalDateTime.ofInstant(Instant.EPOCH.plusSeconds(1), ZoneOffset.UTC);
        var result = new TransferViews.Detail("1", "3", "调拨", "PROCESSING", 1, null, null, 1L, "3",
                "2026-01-01", "2026-01-01", null, 0, List.of(), List.of(), 0, 0, 0, 0, 0, 0, null, null);
        when(reads.lockedReceipt(3, "transfer:" + operation, "key")).thenReturn(new TransferReadRepository.Receipt(
                5, expires, hash, json.writeValueAsString(result)));
    }
}
