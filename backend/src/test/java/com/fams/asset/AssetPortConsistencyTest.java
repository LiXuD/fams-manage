package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AssetPortConsistencyTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void missingAssetOrWrongRowCountCannotSupplyGeneratedKey() {
        var key = new AssetWrite.GeneratedKey();
        assertThatThrownBy(() -> key.requiredId(1)).isInstanceOf(IllegalStateException.class);
        key.setId(5);
        assertThatThrownBy(() -> key.requiredId(0)).isInstanceOf(IllegalStateException.class);
        assertThat(key.requiredId(1)).isEqualTo(5L);
        var lost = new AssetLossRepository(db);
        assertThat(lost.lockActiveWarehouse(1L)).isFalse();
        assertThat(lost.lockActiveLocation(2L, 1L)).isFalse();
        when(db.queryForList(contains("FROM fams_warehouse"), eq(Long.class), eq(1L))).thenReturn(List.of(1L));
        when(db.queryForList(contains("FROM fams_location"), eq(Long.class), eq(2L), eq(1L))).thenReturn(List.of(2L));
        assertThat(lost.lockActiveWarehouse(1L)).isTrue();
        assertThat(lost.lockActiveLocation(2L, 1L)).isTrue();
    }

    @Test
    void validateInventoryIdentityAndBoundsBeforeLocking() {
        var read = new AssetInventoryReadPort(db, null);
        assertThat(read.identify("SCAN", "short")).isEmpty();
        var review = new AssetInventoryReviewPort(db);
        assertThat(review.contexts(List.of(), Instant.EPOCH)).isEmpty();
        for (var ids : List.of(Collections.nCopies(201, 1L), Arrays.asList(1L, null), List.of(0L))) {
            assertThatThrownBy(() -> review.contexts(ids, Instant.EPOCH)).hasMessage("Inventory asset batch invalid");
        }
        verifyNoInteractions(db);
        assertThat(read.currentSnapshot(1)).isNull();
        assertThat(review.matchesVersion(1, 0)).isFalse();
        for (Object value : List.of(Timestamp.from(Instant.EPOCH), LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC))) {
            Instant instant = ReflectionTestUtils.invokeMethod(review, "instant", value);
            assertThat(instant).isEqualTo(Instant.EPOCH);
        }
    }

    @ParameterizedTest
    @CsvSource({"DRAFT,NORMAL,IN_STOCK", "ACTIVE,LOST,IN_USE", "ACTIVE,NORMAL,BORROWED"})
    void transferSourceMustRemainActiveNormalAndTransferable(String stage, String exception, String lifecycle) {
        var service = new AssetTransferPort(db, mapper, json);
        assertThatThrownBy(() -> service.snapshot(1, 1)).hasMessage("ASSET_NOT_FOUND");
        var source = new AssetTransferPort.Snapshot(1L, 1, "A", "设备", 2L, "PERSONAL", 2L, 3L,
                null, null, 4L, lifecycle, exception, stage, 5L);
        doReturn(List.of(source)).when(db).query(contains("FROM fams_asset WHERE"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        assertThatThrownBy(() -> service.snapshot(1, 1)).hasMessage("TRANSFER_SOURCE_CHANGED");
    }

    @Test
    void lossRecoveryLockMustActuallyMoveBeforeAdoption() {
        var port = new AssetReturnPort(db, mapper, json);
        rejectAdoption(port, "ASSET_RETURN_CHANGED");
        var data = json.createObjectNode().put("id", 1).put("version", 1).put("cardStage", "ACTIVE")
                .put("exceptionStatus", "NORMAL").put("lifecycleStatus", "IN_USE");
        doAnswer(call -> {
            DataClassRowMapper<?> mapping = call.getArgument(1);
            return List.of(json.treeToValue(data, mapping.getMappedClass()));
        }).when(db).query(contains("FROM fams_asset WHERE"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        rejectAdoption(port, "ASSET_RETURN_CHANGED");
        data.put("version", 2);
        rejectAdoption(port, "RETURN_LOCK_CHANGED");
        assertThatThrownBy(() -> port.prepareLegacyMissingReturn(1, 2, 3, 4, Instant.EPOCH))
                .hasMessage("RETURN_ASSET_CHANGED");
        verifyNoInteractions(mapper);
    }

    private void rejectAdoption(AssetReturnPort port, String code) {
        assertThatThrownBy(() -> port.adoptLossRecovery(1, 2, 3, 4, 5, 6))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(code);
    }
}
