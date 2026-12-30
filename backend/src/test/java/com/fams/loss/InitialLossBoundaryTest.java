package com.fams.loss;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetLossPort;
import com.fams.business.InitialScrapPort;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class InitialLossBoundaryTest {
    @ParameterizedTest
    @CsvSource({"FACTORY_REPAIR,FACTORY_REPAIR,,2,-2,-1", "FACTORY_REPAIR,FACTORY_REPAIR,1,,-2,-1",
            "SCRAPPED,SCRAPPED,,,-2,-1", "IN_STOCK,IN_USE,,,-2,-1", "IN_USE,IN_USE,,,-1,-2", "IN_USE,IN_USE,,,0,1"})
    void inconsistentLifecycleFactoryLinkOrChronologyCannotOpenLoss(
            String before, String actual, Long repair, Long round, int lastSeen, int confirmed) {
        var db = mock(JdbcTemplate.class);
        var assets = mock(AssetLossPort.class);
        var snapshot = mock(AssetLossPort.Snapshot.class);
        when(snapshot.lifecycle()).thenReturn(actual);
        when(assets.factorySubmission(1, 0)).thenReturn(snapshot);
        when(assets.initialLossSnapshot(1)).thenReturn(snapshot);
        var opening = new InitialScrapPort.Opening(1, before, "原因", "现状", "遗失核销",
                2, UUID.randomUUID(), 2, Instant.EPOCH);
        var facts = new InitialScrapPort.LossFacts(Instant.EPOCH.plusSeconds(lastSeen), "位置",
                Instant.EPOCH.plusSeconds(confirmed), "凭证");
        var service = new LossInitialPort(db, assets, new ObjectMapper());
        assertThatThrownBy(() -> service.open(opening, facts, LocalDate.EPOCH, "UTC", repair, round))
                .isInstanceOf(IllegalStateException.class).hasMessage("ASSET_IMPORT_INITIAL_LOSS_INVALID");
        verifyNoInteractions(db);
    }
}
