package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class ScrapStockReturnTest {
    private enum Path {
        CORRECTION, REVERSAL, RECOVERY
    }

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetScrapPort port = new AssetScrapPort(db, mapper, json);

    @ParameterizedTest
    @EnumSource(Path.class)
    void rejectUnavailableTargetBeforeUpdatingCard(Path path) {
        reject(path, "A01", "S01", "SCRAP_" + path + "_TARGET_CHANGED");
        if (path == Path.RECOVERY) {
            activeWarehouse();
            reject(path, "A01", "S01", "SCRAP_RECOVERY_TEMPORARY_CHANGED");
        }
        verify(db, never()).update(startsWith("UPDATE fams_asset"), any(Object[].class));
    }

    @ParameterizedTest
    @EnumSource(Path.class)
    void identityAndStatusAreRecheckedForEachReturnPath(Path path) {
        activeWarehouse();
        activeTemporaryLocation();
        String lifecycle = path == Path.CORRECTION ? "PENDING_SCRAP" : "SCRAPPED";
        String conflict = "SCRAP_PHYSICAL_IDENTITY_CHANGED";
        identity(lifecycle, "NORMAL", "S01");
        reject(path, "other", "S01", conflict);
        reject(path, "A01", "other", conflict);
        reject(path, "A01", null, conflict);
        identity("IN_USE", "NORMAL", "S01");
        reject(path, "A01", "S01", conflict);
        identity(lifecycle, "SEARCHING", "S01");
        reject(path, "A01", "S01", conflict);
        verify(db, never()).update(startsWith("UPDATE fams_asset"), any(Object[].class));
    }

    @ParameterizedTest
    @EnumSource(Path.class)
    void lostVersionRaceNeverCreatesSuccessEvent(Path path) {
        activeWarehouse();
        activeTemporaryLocation();
        String lifecycle = path == Path.CORRECTION ? "PENDING_SCRAP" : "SCRAPPED";
        identity(lifecycle, path == Path.RECOVERY ? "LOST" : "NORMAL", null);
        reject(path, " A01 ", null, "SCRAP_ASSET_CHANGED");
        verify(db).update(startsWith("UPDATE fams_asset"), eq(8L), eq(4L), eq(Instant.EPOCH), eq(6L), eq(1L), eq(2L));
    }

    @Test
    void laterLockPreventsReversalAndDisposition() {
        when(db.queryForList(contains("FROM fams_asset WHERE"), eq(Long.class), eq(1L), eq(2L)))
                .thenReturn(List.of(1L));
        when(db.queryForList(contains("FROM fams_asset_business_lock"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(9L));
        doAnswer(call -> List.of(mockIdentity(call.getArgument(1), "SCRAPPED", "NORMAL", "S01")))
                .when(db).query(contains("asset_code"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L), eq(2L));
        assertThatThrownBy(() -> port.requireReversibleAsset(1, 2)).hasMessage("SCRAP_ASSET_OR_LOCK_CHANGED");
        assertThatThrownBy(() -> port.requireDispositionAsset(1, 2, "A01", "S01"))
                .hasMessage("SCRAP_ASSET_OR_LOCK_CHANGED");
        verifyNoInteractions(mapper);
    }

    private void activeWarehouse() {
        when(db.queryForList(contains("SELECT l.warehouse_id"), eq(Long.class), eq(4L), eq(5L)))
                .thenReturn(List.of(8L));
    }

    private void activeTemporaryLocation() {
        when(db.queryForList(contains("SELECT l.id"), eq(Long.class), eq(7L))).thenReturn(List.of(7L));
    }

    private void identity(String lifecycle, String exception, String serial) {
        doAnswer(call -> mockIdentity(call.getArgument(1), lifecycle, exception, serial)).when(db)
                .queryForObject(contains("asset_code"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
    }

    private Object mockIdentity(DataClassRowMapper<?> mapping, String lifecycle, String exception, String serial) {
        var data = json.createObjectNode().put("assetCode", "A01").put("serialNumber", serial)
                .put("lifecycleStatus", lifecycle).put("exceptionStatus", exception);
        return json.treeToValue(data, mapping.getMappedClass());
    }

    private void reject(Path path, String code, String serial, String expected) {
        assertThatThrownBy(() -> {
            switch (path) {
                case CORRECTION -> port.restoreCorrected(1, 2, 3, 4, 5, code, serial, 6, Instant.EPOCH);
                case REVERSAL -> port.reverseToStock(1, 2, 3, 4, 5, code, serial, 6, Instant.EPOCH);
                case RECOVERY -> port.reregisterToStock(1, 2, 3, 7, 4, 5, code, serial, 6, Instant.EPOCH);
            }
        }).isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(expected);
        verifyNoInteractions(mapper);
    }
}
