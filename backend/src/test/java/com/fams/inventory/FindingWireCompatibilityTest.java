package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class FindingWireCompatibilityTest {
    private static final Instant TIME = Instant.parse("2026-01-02T00:00:00.123Z");
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void nestedIdentifiersKeepPrecisionAndQuantitiesRemainNumeric() {
        long id = 9007199254740993L;
        var row = Map.of("facts_json", "{\"asset_id\":9007199254740993,\"itemId\":4,\"count\":3}",
                "items_json", List.of(Map.of("id", id)), "time", Timestamp.from(TIME),
                "local", LocalDateTime.ofInstant(TIME, ZoneOffset.UTC));
        var tree = FindingViews.wiredTree(json, row);
        assertThat(tree.at("/facts_json/asset_id").textValue()).isEqualTo(Long.toString(id));
        assertThat(tree.at("/facts_json/itemId").textValue()).isEqualTo("4");
        assertThat(tree.at("/facts_json/count").intValue()).isEqualTo(3);
        assertThat(tree.at("/items_json/0/id").textValue()).isEqualTo(Long.toString(id));
        assertThat(tree.path("time").textValue()).isEqualTo(TIME.toString());
        assertThat(tree.path("local").textValue()).isEqualTo(TIME.toString());
    }

    @Test
    void absentColumnsAreNullInTypedAndLegacyReviewRows() {
        var observation = mock(InventoryNormalReviewRepository.Observation.class);
        when(observation.factsJson()).thenReturn("{\"taskId\":12}");
        var review = FindingViews.reviewObservation(json, observation);
        assertThat(review.factsJson().path("taskId").textValue()).isEqualTo("12");
        assertThat(review.receiptJson()).isNull();
        assertThat(FindingViews.wiredJson(json, Map.of(), "receipt_json")).isNull();
    }

    @Test
    void legacyDatetimeAndPreviouslyFormattedTimeRemainUtc() {
        var row = FindingViews.observation(json, Map.of("assignment_version", 1, "recheck_generation", 0,
                "raw_observed_at", LocalDateTime.ofInstant(TIME, ZoneOffset.UTC), "received_at", TIME.toString()));
        assertThat(row.rawObservedAt()).isEqualTo(TIME.toString());
        assertThat(row.receivedAt()).isEqualTo(TIME.toString());
        assertThat(row.receiptJson()).isNull();
    }
}
