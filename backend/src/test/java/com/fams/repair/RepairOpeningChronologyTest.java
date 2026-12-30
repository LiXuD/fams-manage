package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetRepairPort;
import com.fams.business.InitialRepairPort;
import com.fams.loan.LoanRepairPort;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class RepairOpeningChronologyTest {
    private static final Instant NOW = Instant.parse("2026-01-01T16:10:00Z");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RepairInitialRepository repository = mock(RepairInitialRepository.class);
    private final AssetRepairPort assets = mock(AssetRepairPort.class);
    private final RepairInitialPort service = new RepairInitialPort(db, repository,
            new ObjectMapper(), assets, mock(LoanRepairPort.class));

    @ParameterizedTest
    @CsvSource({"-1,-2,0,2", "0,1,1,2", "-3,-2,-3,2", "-3,-2,1,2", "-3,-2,0,1"})
    void chronologyUsesFrozenTimezoneForDispatchDate(int occurred, int accepted, int dispatched, int day) {
        var factory = new InitialRepairPort.Factory(1, "厂家", "联系人", "123", "地址", NOW.plusSeconds(dispatched),
                "凭证", LocalDate.of(2026, 1, day), "NO_COST", BigDecimal.ZERO);
        var facts = new InitialRepairPort.Facts("已寄出", "故障", "LOW", NOW.plusSeconds(occurred),
                NOW.plusSeconds(accepted), null, "证据", factory);
        String code = day == 1 ? "ASSET_IMPORT_INITIAL_FACTORY_DATE_INVALID" : "ASSET_IMPORT_INITIAL_REPAIR_TIME_INVALID";
        assertThatThrownBy(() -> service.open(opening(facts))).isInstanceOf(IllegalStateException.class).hasMessage(code);
        verifyNoInteractions(assets, db, repository);
    }

    @Test
    void transferredRepairRecordsPhysicalLocationAndHandler() {
        var facts = new InitialRepairPort.Facts("移出接修", "故障", "LOW", NOW, NOW, 3L, "证据", null);
        var snapshot = new AssetRepairPort.Snapshot("1", "A", "设备", 0, "IN_STOCK", "STORAGE",
                null, "2", null, null, "3", "4", "库位");
        when(assets.beginInitialRepair(1, false)).thenReturn(snapshot);
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(4L);
        when(repository.lockLocationVersion(3L)).thenReturn(5L);
        when(db.queryForObject(contains("SELECT employee_id"), eq(Long.class), eq(2L))).thenReturn(6L);
        service.open(opening(facts));
        verify(db).update(contains("INSERT INTO fams_repair_physical_handling"),
                eq(4L), eq(6L), eq(3L), eq(5L), eq(NOW), eq("证据"), eq(2L), eq(NOW));
        verify(db).update(contains("INSERT INTO fams_asset_business_lock"), any(Object[].class));
    }

    private InitialRepairPort.Opening opening(InitialRepairPort.Facts facts) {
        return new InitialRepairPort.Opening(1, "S", facts, UUID.randomUUID(), 2, 2, "operator", 3, "Asia/Shanghai", NOW);
    }
}
