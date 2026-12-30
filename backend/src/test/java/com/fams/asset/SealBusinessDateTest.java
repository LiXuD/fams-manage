package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Date;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class SealBusinessDateTest {
    private static final Instant OBSERVED = Instant.parse("2026-12-26T16:00:00Z");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetInventorySealPort seal = new AssetInventorySealPort(db);

    @Test
    void invalidOrDuplicateAssetBatchCannotAcquireLocks() {
        assertThat(seal.lock(List.of())).isTrue();
        invalidIds(Collections.nCopies(201, 1L));
        invalidIds(Arrays.asList(1L, null));
        invalidIds(List.of(0L));
        invalidIds(List.of(2L, 2L));
        verifyNoInteractions(db);
    }

    private void invalidIds(List<Long> ids) {
        assertThatThrownBy(() -> seal.lock(ids)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Inventory seal asset batch invalid");
    }

    @Test
    void missingOrInactiveRowsBlockEntireSortedBatch() {
        when(db.queryForList(contains("ORDER BY id FOR UPDATE"), eq(String.class), eq(1L), eq(2L)))
                .thenReturn(List.of("ACTIVE")).thenReturn(List.of("ACTIVE", "DRAFT"))
                .thenReturn(List.of("ACTIVE", "ACTIVE"));
        var batch = List.of(2L, 1L);
        assertThat(seal.lock(batch)).isFalse();
        assertThat(seal.lock(batch)).isFalse();
        assertThat(seal.lock(batch)).isTrue();
    }

    @Test
    void invalidObservationsNeverAdvanceAnyDate() {
        var valid = observation(1, 2, OBSERVED);
        invalidRows(Collections.nCopies(201, valid));
        invalidRows(Arrays.asList(valid, null));
        invalidRows(List.of(observation(0, 2, OBSERVED)));
        invalidRows(List.of(observation(1, 0, OBSERVED)));
        invalidRows(List.of(observation(1, 2, null)));
        invalidRows(List.of(valid, observation(1, 3, OBSERVED)));
        verifyNoInteractions(db);
        assertThatThrownBy(() -> seal.advance(List.of(valid), ZONE))
                .isInstanceOf(IllegalStateException.class).hasMessage("Inventory seal asset unavailable");
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private void invalidRows(List<AssetInventorySealPort.AcceptedObservation> rows) {
        assertThatThrownBy(() -> seal.advance(rows, ZONE)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Inventory accepted-date batch invalid");
    }

    @Test
    void frozenZoneDeterminesBusinessDayAndEarlierEvidenceNeverRegressesIt() throws Exception {
        var date = LocalDate.of(2026, 12, 27);
        when(db.queryForList(contains("ORDER BY id"), eq(String.class), eq(1L)))
                .thenReturn(List.of("ACTIVE"));
        var row = mock(ResultSet.class);
        doAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(row, 0)).when(db)
                .queryForObject(contains("last_inventory_business_date"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        var observations = List.of(observation(1, 2, OBSERVED));
        var initial = seal.advance(observations, ZONE).getFirst();
        assertThat(initial.businessDate()).isEqualTo(date);
        assertThat(initial.previousDate()).isNull();
        assertThat(initial.effectiveDate()).isEqualTo(date);
        when(row.getDate(1)).thenReturn(Date.valueOf(date.plusDays(1)));
        assertThat(seal.advance(observations, ZONE).getFirst().effectiveDate()).isEqualTo(date.plusDays(1));
        when(row.getDate(1)).thenReturn(Date.valueOf(date));
        assertThat(seal.advance(observations, ZONE).getFirst().effectiveDate()).isEqualTo(date);
        verify(db).update(contains("UPDATE fams_asset"), eq(Date.valueOf(date)), eq(1L));
        when(row.getDate(1)).thenReturn(Date.valueOf(date.minusDays(1)));
        assertThat(seal.advance(observations, ZONE).getFirst().effectiveDate()).isEqualTo(date);
    }

    private AssetInventorySealPort.AcceptedObservation observation(long asset, long id, Instant time) {
        return new AssetInventorySealPort.AcceptedObservation(asset, id, time);
    }
}
