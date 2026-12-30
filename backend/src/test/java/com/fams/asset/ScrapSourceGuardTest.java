package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import java.time.Instant;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class ScrapSourceGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetScrapPort port = new AssetScrapPort(db, mapper, json);
    private static final Instant NOW = Instant.EPOCH;

    @Test
    void standaloneRequiresAvailableVersionAndNoOtherLock() {
        var actor = mock(RequisitionActorContext.Current.class);
        when(actor.globalApplicant()).thenReturn(true);
        reject("ASSET_NOT_FOUND", () -> port.standaloneSource(actor, 1, 2));
        var row = mock(AssetScrapPort.SourceRow.class);
        doReturn(List.of(row)).when(db).query(contains("WHERE id=?"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        reject("SCRAP_ASSET_CHANGED", () -> port.standaloneSource(actor, 1, 2));
        when(row.version()).thenReturn(2L);
        reject("SCRAP_SOURCE_NOT_ELIGIBLE", () -> port.standaloneSource(actor, 1, 2));
        when(row.cardStage()).thenReturn("ACTIVE");
        reject("SCRAP_SOURCE_NOT_ELIGIBLE", () -> port.standaloneSource(actor, 1, 2));
        when(row.exceptionStatus()).thenReturn("NORMAL");
        when(row.lifecycleStatus()).thenReturn("IN_USE");
        when(db.queryForList(contains("business_lock"), eq(Long.class), eq(1L))).thenReturn(List.of(7L));
        reject("SCRAP_ASSET_LOCKED", () -> port.standaloneSource(actor, 1, 2));
    }

    @Test
    void lostFreezeOrMissingPendingLockCannotCreateAnEvent() {
        reject("SCRAP_ASSET_CHANGED", () -> port.freezeStandalone(1, 2, 3, 4, NOW));
        reject("SCRAP_ASSET_CHANGED", () -> port.freezeRepair(1, 2, 3, 4, NOW, true));
        reject("SCRAP_ASSET_OR_LOCK_CHANGED", () -> port.requirePending(1, 2, 3, 4));
        reject("SCRAP_ASSET_CHANGED", () -> port.repairSource(1, 2, false));
        reject("SCRAP_ASSET_OR_LOCK_CHANGED", () -> port.lossSource(1, 2, "IN_USE", json.createObjectNode()));
        verifyNoInteractions(mapper);
    }

    @Test
    void frozenAssetAndConditionalWriteBothRequiredForLinkedScrap() {
        when(db.queryForList(contains("JOIN fams_asset_business_lock"), eq(Long.class), any(Object[].class)))
                .thenReturn(List.of(1L));
        var source = json.createObjectNode().put("custody_type", "STORAGE").put("storage_warehouse_id", 3)
                .put("current_location_id", 4).put("lifecycle_status", "IN_STOCK");
        reject("SCRAP_ASSET_CHANGED", () -> port.requireFrozenRepair(1, 2, source));
        reject("SCRAP_LOSS_ASSET_CHANGED", () -> port.executeLoss(1, 2, 3, 4, source, 5, NOW));
        assertThat(port.restoreLoss(1, 2, 3, source, 5, NOW)).isFalse();
        assertThat(port.restoreRepair(1, 2, 3, source, 5, NOW, true)).isFalse();
        var row = new AssetScrapPort.SourceRow(1, "A", "设备", "S", "PENDING_SCRAP", "NORMAL",
                "ACTIVE", "STORAGE", 3L, 4L, null, null, null, 2);
        doReturn(List.of(row)).when(db).query(contains("WHERE id=? AND version=?"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(1L), eq(2L), eq("PENDING_SCRAP"), any(String.class));
        reject("SCRAP_ASSET_CHANGED", () -> port.executeFactory(1, 2, 3, 4, source, 5, NOW));
        reject("SCRAP_LOSS_ASSET_CHANGED", () -> port.executeLoss(1, 2, 3, 4, source, 5, NOW));
        assertThat(port.restoreRepair(1, 2, 3, source, 5, NOW, true)).isFalse();
        when(db.queryForList(contains("JOIN fams_location"), eq(Long.class), eq(1L))).thenReturn(List.of(1L));
        reject("SCRAP_ASSET_CHANGED", () -> port.restoreRepair(1, 2, 3, source, 5, NOW, true));
        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @CsvSource({"IN_STOCK,STORAGE,OFFICE,3", "IN_STOCK,STORAGE,BIN,8", "IN_STOCK,STORAGE,BIN,3",
            "IN_USE,SHARED,OFFICE,", "BORROWED,PERSONAL,OFFICE,", "IN_USE,UNKNOWN,OFFICE,", "SCRAPPED,STORAGE,BIN,3"})
    void invalidCustodyNeverRestoresCard(String lifecycle, String custody, String type, Long warehouse) {
        storedCustody(custody);
        assertThat(port.restoreStandalone(1, 2, 3, lifecycle, 5, NOW)).isFalse();
        location(type, warehouse);
        assertThat(port.restoreStandalone(1, 2, 3, lifecycle, 5, NOW)).isFalse();
        verifyNoInteractions(mapper);
    }

    @Test
    void validWarehouseCannotMaskAStaleCardVersion() {
        storedCustody("STORAGE");
        location("BIN", 3L);
        when(db.queryForList(contains("FROM fams_warehouse"), eq(Long.class), eq(3L))).thenReturn(List.of(3L));
        reject("SCRAP_ASSET_CHANGED", () -> port.restoreStandalone(1, 2, 3, "IN_STOCK", 5, NOW));
        verifyNoInteractions(mapper);
    }

    private void storedCustody(String custody) {
        ObjectNode data = json.createObjectNode().put("custodyType", custody).put("storageWarehouseId", 3L)
                .put("currentLocationId", 4L).put("usingOrganizationId", 7).put("responsibleEmployeeId", 8)
                .put("departmentResponsibleEmployeeId", 9);
        doAnswer(call -> mapped(call.getArgument(1), data)).when(db)
                .queryForObject(contains("SELECT custody_type"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
    }

    private void location(String type, Long warehouse) {
        var data = json.createObjectNode().put("warehouseId", warehouse).put("locationType", type);
        doAnswer(call -> List.of(mapped(call.getArgument(1), data))).when(db)
                .query(contains("SELECT warehouse_id"), ArgumentMatchers.<RowMapper<?>>any(), eq(4L));
    }

    private Object mapped(DataClassRowMapper<?> mapper, ObjectNode data) {
        return json.treeToValue(data, mapper.getMappedClass());
    }

    private void reject(String code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(code);
    }

    @Test
    void lossScrapRejectsCustodyDriftAndAnUnreleasedLock() {
        var row = new AssetScrapPort.SourceRow(1, "A", "设备", null, "IN_USE", "LOST",
                "ACTIVE", "PERSONAL", null, 5L, 3L, 4L, null, 2);
        doReturn(List.of(row)).when(db).query(contains("WHERE id=? AND version=?"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(1L), eq(2L), eq("IN_USE"), eq("LOST"));
        var original = json.createObjectNode().put("custodyType", "PERSONAL").put("locationId", 5)
                .put("usingOrganizationId", 3).put("responsibleEmployeeId", 9);
        reject("SCRAP_ASSET_OR_LOCK_CHANGED", () -> port.lossSource(1, 2, "IN_USE", original));
        original.put("responsibleEmployeeId", 4);
        when(db.queryForList(contains("business_lock"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(7L)).thenReturn(List.of());
        reject("SCRAP_ASSET_OR_LOCK_CHANGED", () -> port.lossSource(1, 2, "IN_USE", original));
        assertThat(port.lossSource(1, 2, "IN_USE", original)).isEqualTo(row);
        verifyNoInteractions(mapper);
    }

    @Test
    void disappearanceOfFrozenCardPreventsRestoringBothSources() {
        var source = json.createObjectNode().put("lifecycle_status", "IN_USE");
        assertThat(port.restoreLoss(1, 2, 3, source, 4, NOW)).isFalse();
        assertThat(port.restoreStandaloneCancellation(1, 2, 3, source, 4, NOW)).isFalse();
        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void matchingFrozenCustodyStillRequiresSuccessfulRestoration(boolean restored) {
        var row = new AssetScrapPort.SourceRow(1, "A", "设备", null, "PENDING_SCRAP", "LOST", "ACTIVE",
                "PERSONAL", null, 5L, 3L, 4L, null, 2);
        doReturn(List.of(row)).when(db).query(contains("WHERE id=? AND version=?"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(1L), eq(2L), eq("PENDING_SCRAP"), eq("LOST"));
        var restore = spy(port);
        doReturn(restored).when(restore).restoreStandalone(1, 2, 3, "IN_USE", 4, NOW);
        var source = (ObjectNode) json.valueToTree(row);
        source.put("lifecycle_status", "IN_USE");
        assertThat(restore.restoreLoss(1, 2, 3, source, 4, NOW)).isEqualTo(restored);
        verify(restore).restoreStandalone(1, 2, 3, "IN_USE", 4, NOW);
    }
}
