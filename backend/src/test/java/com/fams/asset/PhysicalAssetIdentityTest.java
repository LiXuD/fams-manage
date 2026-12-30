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
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class PhysicalAssetIdentityTest {
    private static final String ORIGINAL = "{\"assetId\":\"1\",\"assetCode\":\"A01\",\"serialNumber\":\"S\"}";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final AssetSecretCodec codec = mock(AssetSecretCodec.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetHandoverPort handover = new AssetHandoverPort(db, mapper, codec, json);
    private final AssetFactoryRepairPort factory = new AssetFactoryRepairPort(db, mapper, handover, json);

    @Test
    void observedTagMustResolveToTheSameCard() {
        reject("ASSET_NOT_FOUND", () -> handover.observedCode(1, "tag"));
        when(db.queryForList(contains("SELECT asset_code"), eq(String.class), eq(1L))).thenReturn(List.of("A01"));
        when(codec.hash("tag")).thenReturn("token");
        when(mapper.assetIdByTokenHash("token")).thenReturn(null, 2L, 1L);
        reject("ASSET_PHYSICAL_MISMATCH", () -> handover.observedCode(1, "tag"));
        reject("ASSET_PHYSICAL_MISMATCH", () -> handover.observedCode(1, "tag"));
        assertThat(handover.observedCode(1, "tag")).isEqualTo("A01");
    }

    @ParameterizedTest
    @CsvSource({"DRAFT,IN_STOCK,NORMAL,STORAGE", "ACTIVE,IN_USE,NORMAL,STORAGE",
            "ACTIVE,IN_STOCK,LOST,STORAGE", "ACTIVE,IN_STOCK,NORMAL,PERSONAL"})
    void onlyAvailableStoredCardsCanBeHandedOver(String stage, String lifecycle, String exception, String custody)
            throws Exception {
        reject("ASSET_NOT_FOUND", () -> handover.stock(1, 2));
        card(stage, lifecycle, exception, custody);
        reject("ASSET_HANDOVER_CHANGED", () -> handover.stock(1, 2));
    }

    @Test
    void unknownCustodyCannotAssignAndAStaleUpdateCannotEmitAnEvent() throws Exception {
        card("ACTIVE", "IN_STOCK", "NORMAL", "STORAGE");
        assertThatThrownBy(() -> receive("OTHER")).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ASSET_CUSTODY_INVALID");
        verify(db, never()).update(anyString(), any(Object[].class));
        reject("ASSET_HANDOVER_CHANGED", () -> receive("PERSONAL"));
        reject("ASSET_HANDOVER_CHANGED", () -> receive("SHARED"));
        verify(db).update(startsWith("UPDATE fams_asset"), eq("IN_USE"), eq("PERSONAL"), eq(5L), eq(3L),
                eq(4L), eq(null), eq(6L), eq(Timestamp.from(Instant.EPOCH)), eq(1L), eq(2L));
        verify(db).update(startsWith("UPDATE fams_asset"), eq("IN_USE"), eq("SHARED"), eq(5L), eq(3L),
                eq(null), eq(4L), eq(6L), eq(Timestamp.from(Instant.EPOCH)), eq(1L), eq(2L));
        verifyNoInteractions(mapper);
    }

    private void receive(String custody) {
        handover.receive(1, 2, custody, 3, 4, 5, 6, 7, Instant.EPOCH);
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE,FACTORY_REPAIR,NORMAL,3", "ACTIVE,IN_STOCK,NORMAL,2",
            "DRAFT,FACTORY_REPAIR,NORMAL,2", "ACTIVE,FACTORY_REPAIR,LOST,2"})
    void factorySnapshotRequiresExpectedVersionStageAndStatus(
            String stage, String lifecycle, String exception, long version) throws Exception {
        card(stage, lifecycle, exception, "PERSONAL");
        reject("REPAIR_FACTORY_ASSET_CHANGED", () -> factory.snapshot(1, version, "FACTORY_REPAIR"));
    }

    @Test
    void originalIsPinnedByAssetIdCodeAndSerial() {
        assertThatThrownBy(() -> factory.snapshot(1, 2, "IN_USE")).isInstanceOf(IllegalArgumentException.class);
        reject("REPAIR_FACTORY_ASSET_NOT_FOUND", () -> factory.snapshot(1, 2, "UNDER_REPAIR"));
        var current = new AssetFactoryRepairPort.Identity("1", 2, "A01", "设备", "S", "FACTORY_REPAIR");
        reject("REPAIR_FACTORY_ORIGINAL_CHANGED", () -> factory.requireOriginal(current, ORIGINAL.replace("1", "2")));
        reject("REPAIR_FACTORY_ORIGINAL_CHANGED", () -> factory.requireOriginal(current, ORIGINAL.replace("A01", "B")));
        reject("REPAIR_FACTORY_ORIGINAL_CHANGED", () -> factory.requireOriginal(current, ORIGINAL.replace("S", "X")));
    }

    @Test
    void receivingRequiresLocationAndVersionAndSuccessfulWrite() throws Exception {
        card("ACTIVE", "FACTORY_REPAIR", "NORMAL", "PERSONAL");
        reject("REPAIR_FACTORY_ORIGINAL_SERIAL_MISMATCH", () -> move("X", 3L, 1L));
        reject("REPAIR_FACTORY_LOCATION_REQUIRED", () -> move("S", null, 1L));
        reject("REPAIR_FACTORY_LOCATION_REQUIRED", () -> move("S", 3L, null));
        reject("REPAIR_FACTORY_LOCATION_CHANGED", () -> move("S", 3L, 1L));
        when(db.queryForList(contains("SELECT warehouse_id"), eq(Long.class), eq(3L), eq(1L)))
                .thenReturn(List.of(9L));
        when(db.queryForList(contains("FROM fams_warehouse"), eq(Long.class), eq(9L))).thenReturn(List.of(9L));
        reject("REPAIR_FACTORY_ASSET_CHANGED", () -> move(" s ", 3L, 1L));
        verifyNoInteractions(mapper);
    }

    private void move(String serial, Long location, Long version) {
        factory.move(1, 2, ORIGINAL, true, "A01", serial, location, version, 3, 4, 5, Instant.EPOCH, Instant.EPOCH);
    }

    @Test
    void partsObservationFailsBeforeEventWhenSerialOrVersionChanged() throws Exception {
        card("ACTIVE", "UNDER_REPAIR", "NORMAL", "PERSONAL");
        reject("REPAIR_FACTORY_ORIGINAL_SERIAL_MISMATCH", () -> parts(null));
        reject("REPAIR_FACTORY_ORIGINAL_SERIAL_MISMATCH", () -> parts("other"));
        reject("REPAIR_FACTORY_ASSET_CHANGED", () -> parts("S"));
        verifyNoInteractions(mapper);
    }

    private void parts(String serial) {
        factory.recordPartsObservation(1, 2, ORIGINAL, "A01", serial, 3, 4, 5, 6, Instant.EPOCH, Instant.EPOCH);
    }

    private void card(String stage, String lifecycle, String exception, String custody) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong("id")).thenReturn(1L);
        when(row.getLong("version")).thenReturn(2L);
        when(row.getString("asset_code")).thenReturn("A01");
        when(row.getString("serial_number")).thenReturn("S");
        when(row.getString("card_stage")).thenReturn(stage);
        when(row.getString("custody_type")).thenReturn(custody);
        when(row.getString("lifecycle_status")).thenReturn(lifecycle);
        when(row.getString("exception_status")).thenReturn(exception);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("FROM fams_asset WHERE"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        when(db.queryForList(contains("SELECT asset_code"), eq(String.class), eq(1L))).thenReturn(List.of("A01"));
    }

    private void reject(String code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(code);
    }

    @Test
    void unnumberedOriginalRequiresNoInventedSerial() {
        var port = spy(factory);
        var original = new AssetFactoryRepairPort.Identity("1", 2, "A01", "设备", null, "UNDER_REPAIR");
        doReturn(original).when(port).snapshot(1, 2, "UNDER_REPAIR");
        when(db.queryForList(contains("SELECT asset_code"), eq(String.class), eq(1L))).thenReturn(List.of("A01"));
        String frozen = json.writeValueAsString(original);
        reject("REPAIR_FACTORY_ASSET_CHANGED", () -> port.recordPartsObservation(
                1, 2, frozen, "A01", null, 3, 4, 5, 6, Instant.EPOCH, Instant.EPOCH));
        reject("REPAIR_FACTORY_ASSET_CHANGED", () -> port.move(1, 2, frozen, false,
                "A01", null, null, null, 3, 4, 5, Instant.EPOCH, Instant.EPOCH));
        verifyNoInteractions(mapper);
    }

    @Test
    void receivingSerializedOriginalRequiresObservedSerial() throws Exception {
        card("ACTIVE", "FACTORY_REPAIR", "NORMAL", "PERSONAL");
        reject("REPAIR_FACTORY_ORIGINAL_SERIAL_MISMATCH", () -> move(null, 3L, 1L));
    }
}
