package com.fams.inbound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.InboundActorContext;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class InboundAcceptanceGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InboundTransitionRepository transitions = mock(InboundTransitionRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final InboundService service = new InboundService(db, transitions, null, json, Clock.systemUTC());
    private final InboundActorContext.Actor actor = mock(InboundActorContext.Actor.class);
    private final InboundTransitionRepository.Header header = mock(InboundTransitionRepository.Header.class);
    private final InboundTransitionRepository.Line line = new InboundTransitionRepository.Line(
            2, 3, 4, "PENDING", 5, 6, 7, 8);

    @BeforeEach
    void processing() {
        when(actor.id()).thenReturn(9L);
        when(header.creatorAccountId()).thenReturn(9L);
        when(header.receiptStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(header.businessDate()).thenReturn(LocalDate.of(2026, 1, 1));
        when(transitions.lockHeader(1)).thenReturn(header);
        when(transitions.lockOwner(1)).thenReturn(new InboundTransitionRepository.Owner(1, 9));
        when(transitions.lockLine(1, 2)).thenReturn(line);
        when(transitions.approval(1, 2)).thenReturn(new InboundTransitionRepository.Approval(3, 5, 6, 7, 8));
        when(transitions.lockDraftAsset(3)).thenReturn(asset("PENDING_INBOUND", "WAITING_INBOUND"));
        when(transitions.lockAssetLink(3, 1, 2)).thenReturn(new InboundTransitionRepository.AssetLock(10, 1));
        target("ACTIVE", 6, "ACTIVE", 8, 5L);
    }

    @Test
    void receiptMustBelongToCurrentProcessorAndContainItem() {
        when(transitions.lockLine(1, 2)).thenReturn(null);
        rejected("INBOUND_NOT_FOUND");
        when(transitions.lockOwner(1)).thenReturn(null);
        rejected("INBOUND_NOT_CURRENT_PROCESSOR");
        when(transitions.lockOwner(1)).thenReturn(new InboundTransitionRepository.Owner(1, 10));
        rejected("INBOUND_NOT_CURRENT_PROCESSOR");
        when(header.receiptStatus()).thenReturn("COMPLETED");
        rejected("INBOUND_NOT_PROCESSING");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({",5,7", "8,5,7", "3,8,7", "3,5,8"})
    void acceptanceRequiresApprovalForExactAssetWarehouseAndLocation(Long asset, long warehouse, long location) {
        var scope = asset == null ? null : new InboundTransitionRepository.Approval(asset, warehouse, 6, location, 8);
        when(transitions.approval(1, 2)).thenReturn(scope);
        rejected("INBOUND_APPROVED_SCOPE_MISMATCH");
        verifyNoInteractions(db);
    }

    @Test
    void staleAssetOrLockCannotBeAccepted() {
        when(transitions.lockDraftAsset(3)).thenReturn(asset("DRAFT", "WAITING_INBOUND"),
                asset("PENDING_INBOUND", "IN_USE"), asset("PENDING_INBOUND", "WAITING_INBOUND"));
        rejected("INBOUND_ASSET_STATE_CONFLICT");
        rejected("INBOUND_ASSET_STATE_CONFLICT");
        when(transitions.lockAssetLink(3, 1, 2)).thenReturn(null, new InboundTransitionRepository.AssetLock(10, 2));
        rejected("INBOUND_ASSET_LOCK_CONFLICT");
        rejected("INBOUND_ASSET_LOCK_CONFLICT");
        verifyNoInteractions(db);
    }

    @Test
    void missingDisabledOrStaleWarehouseAndBinAreRejected() {
        when(transitions.lockWarehouse(5)).thenReturn(null);
        rejected("INBOUND_MASTER_DATA_DISABLED");
        target("DISABLED", 6, "ACTIVE", 8, 5L);
        rejected("INBOUND_MASTER_DATA_DISABLED");
        target("ACTIVE", 6, "DISABLED", 8, 5L);
        rejected("INBOUND_MASTER_DATA_DISABLED");
        when(transitions.lockLocation(7)).thenReturn(null);
        rejected("INBOUND_MASTER_DATA_DISABLED");
        target("ACTIVE", 9, "ACTIVE", 8, 5L);
        rejected("INBOUND_REFERENCE_VERSION_CONFLICT");
        target("ACTIVE", 6, "ACTIVE", 9, 5L);
        rejected("INBOUND_REFERENCE_VERSION_CONFLICT");
        target("ACTIVE", 6, "ACTIVE", 8, 9L);
        rejected("INBOUND_WAREHOUSE_LOCATION_MISMATCH");
        verifyNoInteractions(db);
    }

    @Test
    void zeroUpdatedCardsPreventLockRelease() {
        rejected("INBOUND_ASSET_STATE_CONFLICT");
        verify(db).update(startsWith("UPDATE fams_asset SET"), any(Object[].class));
        verify(db, never()).update(startsWith("UPDATE fams_asset_business_lock"), any(Object[].class));
    }

    @Test
    void replacingAFactoryCardCannotChangeItsOrigin() {
        when(header.receiptStatus()).thenReturn("DRAFT");
        when(transitions.lockDraftAsset(3)).thenReturn(asset("DRAFT", "WAITING_INBOUND"));
        var request = InboundDraftRequest.from(Map.of("items", List.of(Map.of(
                "asset", Map.of("id", "3", "version", 4), "targetWarehouse", Map.of("id", "5", "version", 6),
                "targetLocation", Map.of("id", "7", "version", 8)))), json);
        when(transitions.replacementAsset(1)).thenReturn(8L).thenReturn(null);
        when(transitions.replacementByAsset(3)).thenReturn(
                new InboundTransitionRepository.Replacement("source", 3, 8, 1, 2));
        for (int attempt = 0; attempt < 2; attempt++) {
            var failure = assertThrows(InboundFailure.class, () -> service.update(actor, 1, 0, "key", request));
            assertThat(failure.code()).isEqualTo("INBOUND_REPLACEMENT_ORIGIN_IMMUTABLE");
        }
        verifyNoInteractions(db);
    }

    @Test
    void submissionRequiresLinesActiveReferencesAndSuccessfulCardUpdate() {
        when(header.receiptStatus()).thenReturn("DRAFT");
        submitRejected("INBOUND_ASSET_INCOMPLETE");
        when(transitions.lines(1)).thenReturn(List.of(line));
        when(transitions.lockDraftAsset(3)).thenReturn(asset("DRAFT", "WAITING_INBOUND"));
        submitRejected("INBOUND_MASTER_DATA_DISABLED");
        when(db.queryForList(contains("SELECT status"), eq(String.class), any(Object[].class)))
                .thenReturn(List.of("ACTIVE"));
        submitRejected("INBOUND_ASSET_VERSION_CONFLICT");
    }

    @ParameterizedTest
    @CsvSource({",model,unit,1", "1,,unit,1", "1,model,,1", "1,model,unit,"})
    void incompleteCardsCannotAcquireLocks(Long category, String model, String unit, Long organization) {
        when(header.receiptStatus()).thenReturn("DRAFT");
        when(transitions.lines(1)).thenReturn(List.of(line));
        when(transitions.lockDraftAsset(3)).thenReturn(new InboundTransitionRepository.DraftAsset(
                3, 4, 9, "DRAFT", "WAITING_INBOUND", "NORMAL", "A01", "设备", category, model, unit, organization));
        submitRejected("INBOUND_ASSET_INCOMPLETE");
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private void submitRejected(String code) {
        assertThat(assertThrows(InboundFailure.class, () -> service.submit(actor, 1, 0, "key")).code()).isEqualTo(code);
    }

    private void rejected(String code) {
        var input = new InboundRequest.Acceptance("{}", json.valueToTree(4), json.valueToTree(1),
                json.valueToTree("A01"), null);
        var failure = assertThrows(InboundFailure.class, () -> service.accept(actor, 1, 2, 0, "key", input));
        assertThat(failure.code()).isEqualTo(code);
    }

    private void target(String warehouse, long warehouseVersion, String location, long locationVersion, Long parent) {
        when(transitions.lockWarehouse(5)).thenReturn(
                new InboundTransitionRepository.Warehouse(5, warehouseVersion, warehouse, "W", "仓库"));
        when(transitions.lockLocation(7)).thenReturn(
                new InboundTransitionRepository.Location(7, locationVersion, location, "L", "库位", parent));
    }

    private InboundTransitionRepository.DraftAsset asset(String stage, String lifecycle) {
        return new InboundTransitionRepository.DraftAsset(3, 4, 9, stage, lifecycle, "NORMAL", "A01", "设备",
                1L, "型号", "台", 1L);
    }
}
