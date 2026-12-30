package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class DispositionIdentityTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final AssetScrapPort service = new AssetScrapPort(db, mapper, json);

    @ParameterizedTest
    @CsvSource({"A01,S,S,true", "A01,S,,false", "A01,S,X,false", "A01,,X,true", "OTHER,S,S,false"})
    void exactAssetAndAnyRegisteredSerialAreRequired(String code, String registered, String observed, boolean valid) {
        doAnswer(call -> List.of(identity(call.getArgument(1), registered, "NORMAL"))).when(db)
                .query(contains("asset_code"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L), eq(2L));
        if (valid) {
            assertThatCode(() -> service.requireDispositionAsset(1, 2, code, observed)).doesNotThrowAnyException();
        } else {
            assertThatThrownBy(() -> service.requireDispositionAsset(1, 2, code, observed))
                    .hasMessage("SCRAP_PHYSICAL_IDENTITY_CHANGED");
        }
    }

    @Test
    void missingCardAndLaterLockBlockAllDispositionPaths() {
        String changed = "SCRAP_ASSET_OR_LOCK_CHANGED";
        assertThatThrownBy(() -> service.requireDispositionAsset(1, 2, "A01", "S")).hasMessage(changed);
        assertThatThrownBy(() -> service.requireReversibleAsset(1, 2)).hasMessage(changed);
        assertThatThrownBy(() -> service.requireRecoverableAsset(1, 2)).hasMessage(changed);
        when(db.queryForList(contains("FROM fams_asset WHERE"), eq(Long.class), eq(1L), eq(2L)))
                .thenReturn(List.of(1L));
        when(db.queryForList(contains("FROM fams_asset_business_lock"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(9L));
        assertThatThrownBy(() -> service.requireRecoverableAsset(1, 2)).hasMessage(changed);
    }

    @Test
    void executionRechecksSerialLocationAndGuardedUpdateBeforeRecordingEvent() {
        when(db.queryForList(contains("JOIN fams_asset_business_lock"), eq(Long.class), any(Object[].class)))
                .thenReturn(List.of(1L));
        stored("S", "NORMAL");
        reject(null, "SCRAP_PHYSICAL_IDENTITY_CHANGED");
        reject("other", "SCRAP_PHYSICAL_IDENTITY_CHANGED");
        stored("S", "LOST");
        reject("S", "SCRAP_PHYSICAL_IDENTITY_CHANGED");
        stored("S", "NORMAL");
        reject("S", "SCRAP_LOCATION_CHANGED");
        when(db.queryForList(contains("FROM fams_location"), eq(Long.class), eq(5L), eq(6L)))
                .thenReturn(List.of(5L));
        reject("S", "SCRAP_ASSET_CHANGED");
        verifyNoInteractions(mapper);
    }

    private void reject(String serial, String expected) {
        assertThatThrownBy(() -> service.executeStandalone(1, 2, 3, 4, "A01", serial, 5, 6, 7, Instant.EPOCH))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(expected);
    }

    private void stored(String serial, String exception) {
        doAnswer(call -> identity(call.getArgument(1), serial, exception)).when(db)
                .queryForObject(contains("asset_code"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
    }

    private Object identity(DataClassRowMapper<?> mapper, String serial, String exception) {
        var value = json.createObjectNode().put("assetCode", "A01").put("serialNumber", serial)
                .put("lifecycleStatus", "PENDING_SCRAP").put("exceptionStatus", exception);
        return json.treeToValue(value, mapper.getMappedClass());
    }
}
