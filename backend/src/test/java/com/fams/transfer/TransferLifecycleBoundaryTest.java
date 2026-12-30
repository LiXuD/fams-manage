package com.fams.transfer;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class TransferLifecycleBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final TransferReadRepository reads = mock(TransferReadRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final TransferReadRepository.Summary request = mock(TransferReadRepository.Summary.class);
    private final TransferReadRepository.Item item = mock(TransferReadRepository.Item.class);
    private final TransferService service = new TransferService(db, reads, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC), actors, mock(AssetTransferPort.class), mock(AssetHandoverPort.class));

    @BeforeEach
    void delivered() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.id()).thenReturn(1L);
        when(current.employeeId()).thenReturn(2L);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(reads.itemRequestId(3)).thenReturn(4L);
        when(reads.lockedRequest(4)).thenReturn(request);
        when(request.processorAccountId()).thenReturn(1L);
        when(request.approvedVersion()).thenReturn(1L);
        when(request.requestStatus()).thenReturn("PROCESSING");
        when(reads.lockedItem(3)).thenReturn(item);
        when(item.requestId()).thenReturn(4L);
        when(item.itemStatus()).thenReturn("DELIVERED");
        when(item.receiverEmployeeId()).thenReturn(2L);
        when(item.targetSnapshotJson()).thenReturn("""
                {"custodyType":"PERSONAL","locationId":5,"employeeId":2,"referenceVersions":{}}
                """);
        when(reads.lockedAssetIds(item)).thenReturn(List.of(6L));
    }

    @Test
    void receiptNeedsPhysicalCheckAndRefusalRequiresReasonBeforeGrantConsumption() {
        when(reads.lockedGrantIds(any())).thenReturn(List.of(7L));
        reject("TRANSFER_PHYSICAL_CHECK_REQUIRED", () -> refuse(false, "拒收"));
        reject("TRANSFER_REFUSAL_REASON_REQUIRED", () -> refuse(true, null));
        reject("TRANSFER_REFUSAL_REASON_REQUIRED", () -> refuse(true, " "));
        verifyNoInteractions(db);
    }

    private void refuse(boolean checked, String reason) {
        var input = new TransferController.Receipt("a".repeat(43), "A", checked, reason);
        service.receipt(actor, 3, 0, "key", "refuse", input);
    }

    @Test
    void proxyAndTargetChangesRequireSameItemAndAssignedProcessor() {
        when(item.requestId()).thenReturn(9L);
        reject("TRANSFER_ITEM_NOT_FOUND", () -> service.proxySnapshot(actor, 4, 3, true));
        reject("TRANSFER_ITEM_NOT_FOUND", () -> service.targetChangeContext(actor, 4, 3));
        when(item.requestId()).thenReturn(4L);
        reject("TRANSFER_PROXY_RECEIPT_NOT_REQUIRED", () -> service.proxySnapshot(actor, 4, 3, true));
        when(item.receiptRequired()).thenReturn(true);
        when(item.receiverEmployeeId()).thenReturn(null);
        reject("TRANSFER_PROXY_RECEIPT_NOT_REQUIRED", () -> service.proxySnapshot(actor, 4, 3, true));
        when(request.processorAccountId()).thenReturn(null);
        reject("TRANSFER_NOT_PROCESSOR", () -> service.proxySnapshot(actor, 4, 3, true));
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        reject("TRANSFER_NOT_PROCESSOR", () -> service.targetChangeContext(actor, 4, 3));
    }

    @Test
    void physicalOperationsRecheckItemAndLockAndRejectUnknownAction() {
        when(item.requestId()).thenReturn(8L);
        reject("TRANSFER_ITEM_NOT_FOUND", () -> physical("recovery"));
        when(item.requestId()).thenReturn(4L);
        when(reads.lockedAssetIds(item)).thenReturn(List.of());
        reject("TRANSFER_LOCK_CHANGED", () -> physical("recovery"));
        when(reads.lockedAssetIds(item)).thenReturn(List.of(1L));
        reject("TRANSFER_ACTION_INVALID", () -> physical("unknown"));
        when(item.itemStatus()).thenReturn("READY");
        reject("TRANSFER_ITEM_CHANGED", () -> physical("recovery"));
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void expiredReplayIsDiscardedAndCannotBypassCurrentItemValidation() {
        when(reads.lockedReceipt(1, "transfer:recovery", "key")).thenReturn(
                new TransferReadRepository.Receipt(7, LocalDateTime.ofInstant(NOW, ZoneOffset.UTC), "old", "{}"));
        when(item.requestId()).thenReturn(9L);
        reject("TRANSFER_ITEM_NOT_FOUND", () -> physical("recovery"));
        verify(db).update("DELETE FROM fams_idempotency_record WHERE id=?", 7L);
    }

    private void physical(String action) {
        var input = new TransferController.Physical("A", "仓库", "凭证", 0, null, null, false);
        service.physical(actor, 4, 3, 0, "key", action, input);
    }

    @Test
    void staleReleaseAndNonCreatorCannotCompleteTransfer() {
        reject("TRANSFER_LOCK_CHANGED", () -> ReflectionTestUtils.invokeMethod(service, "release", item));
        reject("TRANSFER_FORBIDDEN", () -> ReflectionTestUtils.invokeMethod(service, "creator", current, request));
        reject("TRANSFER_ORGANIZATION_REQUIRED", () -> service.catalog(actor, "employee", 0L, 1, 20));
        reject("TRANSFER_ORGANIZATION_REQUIRED", () -> service.catalog(actor, "employee", null, 1, 20));
    }

    private void reject(String code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(TransferFailure.class).hasMessage(code);
    }
}
