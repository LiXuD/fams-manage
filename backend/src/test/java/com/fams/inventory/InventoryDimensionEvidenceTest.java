package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.asset.AssetInventoryReviewPort.Context;
import com.fams.asset.AssetInventoryReviewPort.Movement;
import com.fams.auth.RequisitionActorContext;
import com.fams.inventory.InventoryDifferenceService.DimensionEvidence;
import com.fams.repair.InventoryRepairPort;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class InventoryDimensionEvidenceTest {
    private static final Instant PUBLISHED = Instant.parse("2026-01-01T00:00:00Z");
    private static final String BOOK = """
            {"custodyType":"SHARED","departmentResponsibleEmployeeId":5,"responsibleEmployeeId":6,"locationId":9}
            """;
    private static final String MATCH = """
            {"actual":{"custodyType":"SHARED","responsibleEmployeeId":5,"locationId":9,
                       "condition":"GOOD","unknownReason":"  "}}
            """;
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final InventoryDifferenceService service = new InventoryDifferenceService(db, tasks,
            mock(InventorySelectionRepository.class), new ObjectMapper(), mock(RequisitionActorContext.class),
            assets, null, mock(InventoryRepairPort.class), Clock.systemUTC());

    @ParameterizedTest
    @CsvSource({"CONFLICT_REVIEW,CONFLICT", "OLD_ASSIGNMENT_REVIEW,OLD_ASSIGNMENT", "FINDING_REVIEW,FINDING",
            "LATE_REVIEW,LATE"})
    void specialOutcomeAndReceiptDimensionsAreCombinedOnce(String outcome, String dimension) {
        var evidence = new DimensionEvidence(null, 0, outcome, "{\"differences\":[\"LOCATION\",\"LOCATION\"]}", "{}");
        assertThat(service.requiredDimensions(1, PUBLISHED, evidence)).containsExactlyInAnyOrder("LOCATION", dimension);
        verifyNoInteractions(tasks, assets, db);
    }

    @Test
    void unassignedTimeReviewAlsoNeedsFinding() {
        var evidence = new DimensionEvidence(null, 0, "TIME_REVIEW", "{}", "{}");
        assertThat(service.requiredDimensions(1, PUBLISHED, evidence)).containsExactlyInAnyOrder("TIME", "FINDING");
        verifyNoInteractions(tasks, assets, db);
    }

    @Test
    void sharedAssetUsesDepartmentOwnerAndIgnoresBlankReason() {
        item(null);
        current(new Context(BOOK, List.of()));
        assertThat(service.requiredDimensions(1, PUBLISHED, observation(MATCH))).isEmpty();
    }

    @Test
    void conflictingFactsAndChangedCustodyRequireSeparateDecisions() {
        item(2L);
        current(new Context(BOOK, List.of()));
        var changed = observation("""
                {"actual":{"custodyType":"PERSONAL","responsibleEmployeeId":6,"locationId":9,
                           "condition":"GOOD","unknownReason":"not on site"}}
                """);
        assertThat(service.requiredDimensions(1, PUBLISHED, changed))
                .containsExactlyInAnyOrder("CONFLICT", "USAGE_MODE", "RESPONSIBILITY", "UNKNOWN");
    }

    @Test
    void unavailableOrChangedContextCannotBeTreatedAsStable() {
        item(1L);
        var observation = observation(MATCH);
        when(assets.contexts(List.of(3L), PUBLISHED)).thenReturn(Map.of());
        assertThat(service.requiredDimensions(1, PUBLISHED, observation)).containsExactly("PERIOD_MOVEMENT");
        current(new Context(BOOK.replace("\"locationId\":9", "\"locationId\":8"), List.of()));
        assertThat(service.requiredDimensions(1, PUBLISHED, observation)).containsExactly("PERIOD_MOVEMENT");
        current(new Context(BOOK, List.of(new Movement("7", "TRANSFER", PUBLISHED.plusSeconds(1)))));
        assertThat(service.requiredDimensions(1, PUBLISHED, observation)).containsExactly("PERIOD_MOVEMENT");
    }

    private void item(Long variants) {
        when(tasks.sharedItem(1, 2)).thenReturn(new InventoryTaskRepository.Item(2, 1, 3, 4, BOOK, 7L, 1, 1, 2));
        when(db.queryForObject(contains("COUNT(DISTINCT fact_sha256)"), eq(Long.class), eq(1L), eq(2L), eq(2L)))
                .thenReturn(variants);
    }

    private void current(Context context) {
        when(assets.contexts(List.of(3L), PUBLISHED)).thenReturn(Map.of(3L, context));
    }

    private DimensionEvidence observation(String facts) {
        return new DimensionEvidence(2L, 2, "ACCEPTED", "{}", facts);
    }
}
