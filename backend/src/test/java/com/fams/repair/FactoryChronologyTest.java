package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetFactoryRepairPort;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

class FactoryChronologyTest {
    private static final LocalDateTime START = LocalDateTime.of(2026, 1, 2, 3, 4);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RepairFactoryGuard guard = new RepairFactoryGuard(db, mock(RepairFactoryFactsRepository.class),
            mock(RepairFactoryScopeRepository.class), mock(RepairFactoryRoundRepository.class),
            mock(AssetFactoryRepairPort.class));

    @ParameterizedTest
    @CsvSource({",,10,10", ",5,10,10", "20,5,10,20", "10,5,10,10", ",5,,5"})
    void factoryReceiptCanAdvanceButNeverRewindPhysicalTime(Integer recollected, Integer handled,
            Integer received, int expected) {
        time("FROM fams_repair_return_recollection", recollected);
        time("FROM fams_repair_physical_handling", handled);
        time("FROM fams_repair_factory_round", received);
        assertThat(guard.latestPhysicalTime(1, null)).isEqualTo(START.plusMinutes(expected).toInstant(ZoneOffset.UTC));
    }

    private void time(String query, Integer minute) {
        when(db.queryForList(contains(query), eq(LocalDateTime.class), eq(1L)))
                .thenReturn(minute == null ? List.of() : List.of(START.plusMinutes(minute)));
    }
}
