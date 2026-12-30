package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AssetDestinationGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetTransferPort transfers = new AssetTransferPort(db, mapper, json);
    private final AssetReturnPort returns = new AssetReturnPort(db, mapper, json);

    @ParameterizedTest
    @CsvSource({"IN_STOCK,STORAGE,,,,BIN,1", "IN_STOCK,STORAGE,1,2,,BIN,1", "IN_STOCK,STORAGE,1,,3,BIN,1",
            "IN_STOCK,STORAGE,1,,,OFFICE,1", "IN_STOCK,STORAGE,1,,,BIN,9",
            "IN_USE,PERSONAL,,,3,OFFICE,", "IN_USE,SHARED,,2,,OFFICE,", "IN_USE,PERSONAL,1,2,3,OFFICE,"})
    void custodyDeterminesRequiredReferencesAndLocationType(String lifecycle, String custody,
            Long warehouse, Long org, Long person, String type, Long parent) {
        var source = mock(AssetTransferPort.Snapshot.class);
        when(source.lifecycleStatus()).thenReturn(lifecycle);
        var versions = AssetTransferPort.ReferenceVersions.fromWire(Map.of("location", 2L, "warehouse", 3L));
        var target = new AssetTransferPort.Target(null, custody, org, person, warehouse, 4, versions);
        var location = json.createObjectNode().put("status", "ACTIVE").put("version", 2)
                .put("locationType", type).put("warehouseId", parent);
        row("FROM fams_location", 4, location);
        row("FROM fams_warehouse", 1, json.createObjectNode().put("status", "ACTIVE").put("version", 3));
        assertThatThrownBy(() -> transfers.validateTarget(source, target))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("TRANSFER_TARGET_INVALID");
        verifyNoInteractions(mapper);
    }

    @Test
    void missingAndStaleCardsCannotEnterReturnInspection() {
        reject("ASSET_NOT_FOUND", "NORMAL", 1L, 2L);
        var card = json.createObjectNode().put("id", 1).put("version", 2).put("cardStage", "ACTIVE")
                .put("exceptionStatus", "NORMAL").put("lifecycleStatus", "IN_USE");
        row("FROM fams_asset WHERE", 1, card);
        reject("ASSET_RETURN_CHANGED", "NORMAL", 1L, 2L);
        card.put("version", 1);
        for (String field : List.of("cardStage", "exceptionStatus", "lifecycleStatus")) {
            String value = card.get(field).asText();
            card.put(field, "OTHER");
            reject("ASSET_RETURN_CHANGED", "NORMAL", 1L, 2L);
            card.put(field, value);
        }
        reject("ASSET_RETURN_INVALID", "OTHER", 1L, 2L);
        reject("ASSET_RETURN_INVALID", "NORMAL", null, 2L);
        reject("ASSET_RETURN_INVALID", "DAMAGED", 1L, null);
        verify(db, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(mapper);
    }

    private void reject(String code, String condition, Long warehouse, Long location) {
        assertThatThrownBy(() -> returns.inspect(1, 1, condition, warehouse, location, 3, 4, Instant.EPOCH))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(code);
    }

    private void row(String fragment, long id, Object data) {
        doAnswer(call -> {
            DataClassRowMapper<?> mapping = call.getArgument(1);
            return List.of(json.convertValue(data, mapping.getMappedClass()));
        }).when(db).query(contains(fragment), ArgumentMatchers.<RowMapper<?>>any(), eq(id));
    }

    @Test
    void historicalVersionKeysParticipateInEqualityAndRoundTrip() {
        var versions = AssetTransferPort.ReferenceVersions.fromWire(Map.of("employee", 2L, "legacy", 3L));
        var copy = json.readValue(json.writeValueAsString(versions), AssetTransferPort.ReferenceVersions.class);
        assertThat(versions).isEqualTo(copy).hasSameHashCodeAs(copy);
        assertThat(versions).isNotEqualTo(AssetTransferPort.ReferenceVersions.fromWire(Map.of("employee", 2L)));
        assertThat(versions.equals(Map.of("employee", 2L, "legacy", 3L))).isFalse();
    }

    @Test
    void changingJustSharedCustodianOrWarehouseCountsAsTransfer() {
        var shared = new AssetTransferPort.Snapshot(1L, 2, "A", "设备", 3L, "SHARED", 4L, null, 5L,
                null, 6L, "IN_USE", "NORMAL", "ACTIVE", 1L);
        var stock = new AssetTransferPort.Snapshot(1L, 2, "B", "设备", 3L, "STORAGE", null, null, null,
                7L, 6L, "IN_STOCK", "NORMAL", "ACTIVE", 1L);
        ReflectionTestUtils.invokeMethod(AssetTransferPort.class, "requireCustodyChange", shared,
                new AssetTransferPort.Custody(3L, "SHARED", 4L, null, 8L, null, 6));
        ReflectionTestUtils.invokeMethod(AssetTransferPort.class, "requireCustodyChange", stock,
                new AssetTransferPort.Custody(3L, "STORAGE", null, null, null, 9L, 6));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(AssetTransferPort.class, "requireCustodyChange",
                stock, new AssetTransferPort.Custody(3L, "STORAGE", null, null, null, 7L, 6)))
                .hasMessage("TRANSFER_NO_CHANGE");
    }

    @Test
    void missingReferenceOrLostTransferUpdateNeverEmitsEvent() {
        var source = mock(AssetTransferPort.Snapshot.class);
        when(source.lifecycleStatus()).thenReturn("IN_STOCK");
        var pins = AssetTransferPort.ReferenceVersions.fromWire(Map.of("location", 1L, "warehouse", 1L));
        var target = new AssetTransferPort.Target(null, "STORAGE", null, null, 1L, 2, pins);
        assertThatThrownBy(() -> transfers.validateTarget(source, target)).hasMessage("TRANSFER_REFERENCE_CHANGED");
        var port = spy(transfers);
        doReturn(source).when(port).snapshot(1, 2);
        doReturn(new AssetTransferPort.Custody(3L, "STORAGE", null, null, null, 1L, 2))
                .when(port).validateTarget(source, target);
        assertThatThrownBy(() -> port.complete(1, 2, target, 3, 4, Instant.EPOCH)).hasMessage("TRANSFER_SOURCE_CHANGED");
        verifyNoInteractions(mapper);
    }
}
