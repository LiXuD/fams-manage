package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetHandoverPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.masterdata.RequisitionMasterDataPort;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class HandoverWorkflowBoundaryTest {
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionMasterDataPort references = mock(RequisitionMasterDataPort.class);
    private final RequisitionHandoverRepository repository = mock(RequisitionHandoverRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetHandoverPort stock = mock(AssetHandoverPort.class);
    private final ObjectMapper json = new ObjectMapper();
    private final RequisitionHandoverService service = new RequisitionHandoverService(db, repository, json,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), actors, references, stock, null, null);

    @BeforeEach
    void approved() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "store", 8, 9, Set.of(Role.WAREHOUSE_OPERATOR)));
        when(repository.lockHeader(1)).thenReturn(new RequisitionHandoverRepository.Header(
                1, "R", "REQUISITION", "WAITING_HANDOVER", 1, 0, "{}", null));
        when(repository.lockOwner(1)).thenReturn(new RequisitionHandoverRepository.Owner(7, 1));
        when(repository.hasApprovedDecision(1, 1)).thenReturn(true);
        when(repository.lockDemand(3)).thenReturn(new RequisitionHandoverRepository.Demand(
                1, 5, 1, "PERSONAL", 9, 1, 8L, null, 1, 6, 1, "{}"));
        when(repository.lockAssetLink(10)).thenReturn(
                new RequisitionHandoverRepository.BusinessLock(4, 1, 3, "REQUISITION", 0, null));
        when(references.current(anyString(), any(Long.class), eq(true)))
                .thenReturn(new RequisitionMasterDataPort.MasterReference(1, "active", "ACTIVE", 1, 9L));
    }

    private void allocation(String state, String override) {
        when(repository.lockAllocation(1, 2)).thenReturn(new RequisitionHandoverRepository.Allocation(
                2, 1, 3, 4, 5, 10, state, 0, "{}", override));
    }

    @Test
    void expiredDeliveryReplayMustRevalidateAllocationAndStock() {
        allocation("RECEIVED", null);
        when(repository.lockReplay(7, "handover:deliver", "key"))
                .thenReturn(new RequisitionHandoverRepository.Replay(8, "stale", "{}")).thenReturn(null);
        when(db.queryForObject(contains("expires_at"), eq(Timestamp.class), eq(8L)))
                .thenReturn(Timestamp.from(Instant.EPOCH));
        var input = mock(HandoverInput.Delivery.class);
        assertThatThrownBy(() -> service.deliver(actor, 1, 2, 0, "key", input)).hasMessage("HANDOVER_ALREADY_DELIVERED");
        verify(db).update("DELETE FROM fams_idempotency_record WHERE id=?", 8L);
        allocation("WAITING_DELIVERY", null);
        assertThatThrownBy(() -> service.deliver(actor, 1, 2, 0, "key", input)).hasMessage("HANDOVER_ASSET_CHANGED");
        var action = mock(HandoverInput.WarehouseAction.class);
        assertThatThrownBy(() -> service.warehouseAction(actor, 1, 2, 0, "key", "recover", action))
                .hasMessage("HANDOVER_ASSET_CHANGED");
    }

    @Test
    void deliveryRejectsMissingInactiveOrOutdatedTarget() {
        allocation("WAITING_DELIVERY", null);
        when(references.current("category", 5, true)).thenReturn(null,
                new RequisitionMasterDataPort.MasterReference(5, "type", "DISABLED", 1, null),
                new RequisitionMasterDataPort.MasterReference(5, "type", "ACTIVE", 2, null));
        var input = mock(HandoverInput.Delivery.class);
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThatThrownBy(() -> service.deliver(actor, 1, 2, 0, "key", input)).hasMessage("HANDOVER_TARGET_CHANGED");
        }
    }

    @Test
    void refusalRequiresPhysicalCheckAndNonBlankReason() {
        allocation("DELIVERED_WAITING_RECEIPT", null);
        var unchecked = new HandoverInput.Receipt("a".repeat(43), "A", false, null);
        assertThatThrownBy(() -> service.receipt(actor, 1, 2, 0, "key", unchecked, true))
                .hasMessage("HANDOVER_NOT_DELIVERED");
        when(repository.lockGrant(anyString())).thenReturn(
                new RequisitionHandoverRepository.Grant(2, 7, 8, 0, 0, 1, 0, null));
        when(db.queryForObject(contains("expires_at"), eq(Timestamp.class), anyString()))
                .thenReturn(Timestamp.from(Instant.EPOCH.plusSeconds(60)));
        for (String reason : new String[] {null, " "}) {
            var input = new HandoverInput.Receipt("a".repeat(43), "A", true, reason);
            assertThatThrownBy(() -> service.receipt(actor, 1, 2, 0, "key", input, true))
                    .hasMessage("HANDOVER_REFUSAL_REASON_REQUIRED");
        }
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void closedAllocationCannotExposeReceiptEvenWithRecordedFacts() {
        var facts = new RequisitionHandoverRepository.ReceiptFacts(LocalDateTime.MIN, LocalDateTime.MIN, "office");
        when(repository.receiptFacts(2)).thenReturn(List.of(facts));
        for (String snapshot : List.of("null", "[]", "{}")) {
            allocation("RECEIVED", """
                    {"custodyType":"PERSONAL","organizationId":"9","organizationVersion":1,
                     "employeeId":"8","employeeVersion":1,"locationId":"6","locationVersion":1,
                     "referenceSnapshot":%s}
                    """.formatted(snapshot));
            assertThatThrownBy(() -> service.receiptDetail(actor, 1, 2)).hasMessage("REQUISITION_UNAVAILABLE");
        }
        var legacy = new RequisitionHandoverRepository.PendingReceipt(2, 1, "R", null, 0, facts);
        assertThat(RequisitionViews.pendingReceiptItem(json, legacy).assetSnapshotJson()).isNull();
    }

    @Test
    void proxyReceiptRechecksSnapshotAndChangeRequiresAdmin() {
        allocation("DELIVERED_WAITING_RECEIPT", null);
        when(repository.lockAssetLinkVersion(10)).thenReturn(0L);
        when(stock.stock(4, 5)).thenReturn(mock(AssetHandoverPort.Stock.class));
        assertThatThrownBy(() -> service.proxyReceipt(actor, 1, 2, null, "A", 9))
                .hasMessage("PROXY_RECEIPT_SCOPE_CHANGED");
        assertThatThrownBy(() -> service.applyChangedTarget(actor, 1, 2, null, "A", 3))
                .hasMessage("REQUISITION_FORBIDDEN");
        var controller = new RequisitionHandoverController(service, actors);
        assertThatThrownBy(() -> controller.receipt(1, 2, "other", 0, "key", null))
                .hasMessage("REQUISITION_UNAVAILABLE");
    }

    @Test
    void targetDecoderRejectsNullAndConstraintViolations() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var port = new RequisitionTargetChangePort(service, null, json, factory.getValidator());
            for (String value : List.of("null", "{\"custodyType\":\"PERSONAL\",\"organizationVersion\":0,"
                    + "\"employeeVersion\":0,\"locationVersion\":0}")) {
                assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(port, "decode", json.readTree(value)))
                        .hasMessage("TARGET_CHANGE_TARGET_INVALID");
            }
        }
    }
}
