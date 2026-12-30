package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class InitializationWindowBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant MAX = NOW.plus(30, ChronoUnit.DAYS);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetImportIntakeRepository intake = mock(AssetImportIntakeRepository.class);
    private final AssetInitializationWindowService windows =
            new AssetInitializationWindowService(db, intake, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void requirePositiveIdsReasonAndExpiryWithinThirtyDays() {
        reject(0, 2, "期初", MAX);
        reject(1, 0, "期初", MAX);
        reject(1, 2, null, MAX);
        reject(1, 2, " ", MAX);
        reject(1, 2, "字".repeat(501), MAX);
        reject(1, 2, "期初", null);
        reject(1, 2, "期初", NOW);
        reject(1, 2, "期初", MAX.plusMillis(1));
        verifyNoInteractions(db, intake);
    }

    private void reject(long admin, long operator, String reason, Instant expiry) {
        assertThatThrownBy(() -> windows.open(admin, operator, reason, expiry))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("ASSET_IMPORT_WINDOW_INVALID");
    }

    @Test
    void requireExactlyOneEligibleOperatorBeforeWindowLock() {
        when(db.queryForObject(contains("COUNT(*)"), eq(Integer.class), eq(2L))).thenReturn(null, 0, 2);
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThatThrownBy(() -> windows.open(1, 2, "期初", MAX))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("ASSET_IMPORT_OPERATOR_INVALID");
        }
        verifyNoInteractions(intake);
    }

    @Test
    void expiredWindowCanBeReplacedAtExactBoundary() {
        when(db.queryForObject(contains("COUNT(*)"), eq(Integer.class), eq(2L))).thenReturn(1);
        when(intake.lockOpenWindow()).thenReturn(new AssetImportIntakeRepository.WindowExpiry(
                3, LocalDateTime.ofInstant(NOW, ZoneOffset.UTC)));
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(4L);
        assertThat(windows.open(1, 2, "字".repeat(500), MAX))
                .isEqualTo(new AssetInitializationWindowService.Window("4", "OPEN", "2", MAX));
    }
}
