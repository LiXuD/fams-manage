package com.fams.inbound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.InboundActorContext;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class InboundTransitionGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InboundTransitionRepository rows = mock(InboundTransitionRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final InboundService service = new InboundService(db, rows, null, json, Clock.systemUTC());
    private final InboundActorContext.Actor actor = new InboundActorContext.Actor(1, "operator", "WAREHOUSE_OPERATOR", "id");

    @BeforeEach
    void draft() {
        header("DRAFT");
        when(rows.lockWarehouse(5)).thenReturn(new InboundTransitionRepository.Warehouse(5, 0, "ACTIVE", "W", "仓库"));
        when(rows.lockLocation(6)).thenReturn(new InboundTransitionRepository.Location(6, 0, "ACTIVE", "L", "库位", 5L));
        asset(3, "DRAFT", "WAITING_INBOUND", "NORMAL");
        asset(4, "DRAFT", "WAITING_INBOUND", "NORMAL");
    }

    @Test
    void replacementRemainsSingleAndCannotSwitchCards() {
        var input = body(3, 4);
        reject("INBOUND_PARAMETERS_UNAVAILABLE", () -> service.createDetail(actor, "key", input));
        when(rows.currentParameters()).thenReturn(new InboundTransitionRepository.Parameters(1, """
                {"timezone":"UTC","adminDecisionDeadlineWorkdays":1,"warehouseClaimDeadlineWorkdays":1,
                 "warehouseFirstExecutionDeadlineWorkdays":1}
                """));
        when(rows.replacementByAsset(3)).thenReturn(new InboundTransitionRepository.Replacement("source", 3, 8, 1, 2));
        reject("INBOUND_REPLACEMENT_SINGLE_ASSET_REQUIRED", () -> service.createDetail(actor, "key", input));
        when(rows.replacementAsset(2)).thenReturn(3L);
        reject("INBOUND_REPLACEMENT_ORIGIN_IMMUTABLE", () -> service.update(actor, 2, 1, "key", input));
        reject("INBOUND_REPLACEMENT_ORIGIN_IMMUTABLE", () -> service.update(actor, 2, 1, "key", body(4)));
        verify(db, never()).update(startsWith("DELETE"), any(Object[].class));
    }

    @Test
    void matchingOriginPassesValidationButMissingReadbackIsRejected() {
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(11L);
        when(rows.replacementAsset(2)).thenReturn(3L);
        reject("INBOUND_NOT_FOUND", () -> service.update(actor, 2, 1, "key", body(3)));
        verify(db).update(startsWith("DELETE FROM fams_inbound_receipt_item"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE,WAITING_INBOUND,NORMAL", "DRAFT,IN_USE,NORMAL", "DRAFT,WAITING_INBOUND,LOST"})
    void rejectUnavailableOrLockedDraftBeforeReplacingItems(String stage, String lifecycle, String exception) {
        asset(3, stage, lifecycle, exception);
        reject("INBOUND_ASSET_NOT_DRAFT", () -> service.update(actor, 2, 1, "key", body(3)));
        asset(3, "DRAFT", "WAITING_INBOUND", "NORMAL");
        when(rows.hasActiveAssetLink(3)).thenReturn(true);
        reject("INBOUND_ASSET_LOCKED", () -> service.update(actor, 2, 1, "key", body(3)));
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void cancellationStopsAtFirstFailedConditionalWrite() {
        var cancellation = InboundRequest.from(Map.of("reason", "撤销申请"), json).cancellation();
        Runnable cancel = () -> service.cancel(actor, 2, 1, "key", cancellation);
        reject("INBOUND_VERSION_CONFLICT", cancel);
        header("PENDING_ADMIN_DECISION");
        when(rows.lines(2)).thenReturn(List.of(new InboundTransitionRepository.Line(7, 3, 1, "PENDING", 5, 0, 6, 0)));
        reject("INBOUND_LOCK_RELEASE_CONFLICT", cancel);
        when(db.update(startsWith("UPDATE fams_asset_business_lock"), any(Object[].class))).thenReturn(1);
        reject("INBOUND_ASSET_STATE_CONFLICT", cancel);
        when(db.update(startsWith("UPDATE fams_asset SET"), any(Object[].class))).thenReturn(1);
        reject("INBOUND_TODO_CONFLICT", cancel);
        verify(db, never()).update(startsWith("INSERT INTO fams_audit_event"), any(Object[].class));
    }

    @Test
    void requestShapeAndParameterGuardsUseStableFailureCodes() {
        var decision = InboundRequest.from(Map.of("decision", "APPROVED"), json).decision();
        reject("INBOUND_NOT_PENDING_DECISION", () -> service.decide(actor, 2, 1, "key", decision));
        var line = new InboundDraftRequest.Line(null, null, null);
        reject("INBOUND_REQUEST_INVALID", line::asset);
        reject("INBOUND_PARAMETERS_UNAVAILABLE",
                () -> ReflectionTestUtils.invokeMethod(service, "due", Instant.EPOCH, 1L, "UTC", 1L));
        for (int days : List.of(0, 31)) {
            reject("INBOUND_PARAMETERS_UNAVAILABLE", () -> ReflectionTestUtils.invokeMethod(
                    service, "days", json.createObjectNode().put("duration", days), "duration"));
        }
    }

    @Test
    void updateAndCancelReplaysReturnStoredReceiptWithoutTouchingRows() {
        var input = body(3);
        var cancel = InboundRequest.from(Map.of("reason", "取消入库"), json).cancellation();
        when(rows.lockReplay(1, "updateInboundReceipt", "key")).thenReturn(
                replay("update:2:1", input.fingerprintJson(), "DRAFT"));
        when(rows.lockReplay(1, "cancelInboundReceipt", "key")).thenReturn(
                replay("cancel:2:1", cancel.fingerprintJson(), "CANCELLED"));
        assertThat(service.update(actor, 2, 1, "key", input).status()).isEqualTo("DRAFT");
        assertThat(service.cancel(actor, 2, 1, "key", cancel).status()).isEqualTo("CANCELLED");
        verify(rows, never()).lockHeader(2);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private InboundTransitionRepository.ReceiptReplay replay(String operation, String payload, String status) {
        String digest = ReflectionTestUtils.invokeMethod(service, "digestJson", operation, payload);
        String response = json.writeValueAsString(Map.of("id", "2", "version", 2, "status", status, "items", List.of()));
        return new InboundTransitionRepository.ReceiptReplay(digest, response);
    }

    private void asset(long id, String stage, String lifecycle, String exception) {
        when(rows.lockDraftAsset(id)).thenReturn(new InboundTransitionRepository.DraftAsset(
                id, 1, 1, stage, lifecycle, exception, "A" + id, "设备", 2L, "型号", "台", 3L));
    }

    private void header(String status) {
        when(rows.lockHeader(2)).thenReturn(new InboundTransitionRepository.Header(
                1, 1, status, LocalDate.EPOCH, null, 1, "UTC", 1, 1, 1));
    }

    private InboundDraftRequest body(long... ids) {
        var items = java.util.Arrays.stream(ids).mapToObj(id ->
                Map.of("asset", Map.of("id", id, "version", 1))).toList();
        return InboundDraftRequest.from(Map.of("businessDate", "2026-01-01", "items", items,
                "defaultTargetWarehouse", Map.of("id", 5, "version", 0),
                "defaultTargetLocation", Map.of("id", 6, "version", 0)), json);
    }

    private void reject(String code, Runnable action) {
        assertThat(assertThrows(InboundFailure.class, action::run).code()).isEqualTo(code);
    }
}
