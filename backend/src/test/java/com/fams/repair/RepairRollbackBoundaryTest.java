package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class RepairRollbackBoundaryTest {
    @ParameterizedTest
    @CsvSource({"CLOSED,0,1,false", "WAREHOUSE_PROCESSING,1,1,false", "WAREHOUSE_PROCESSING,0,0,false",
            "WAREHOUSE_PROCESSING,0,2,false", "WAREHOUSE_PROCESSING,0,1,true"})
    void changedRepairOwnershipOrFactoryRoundBlocksRollback(String status, long version, int locks, boolean changed) {
        var db = mock(JdbcTemplate.class);
        var repository = mock(RepairInitialRepository.class);
        var service = new RepairInitialPort(db, repository, new ObjectMapper(), null, null);
        var batch = UUID.randomUUID();
        when(repository.lockSource(1, batch)).thenReturn(new RepairInitialRepository.Source(2, status, version));
        when(repository.lockReversible(1, 2, batch)).thenReturn(locks);
        when(repository.hasChangedRound(2)).thenReturn(changed);
        assertThatThrownBy(() -> service.assertReversible(1, batch)).isInstanceOf(IllegalStateException.class)
                .hasMessage("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        verifyNoInteractions(db);
    }
}
