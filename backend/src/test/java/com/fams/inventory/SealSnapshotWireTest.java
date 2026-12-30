package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class SealSnapshotWireTest {
    private final InventorySealSnapshots snapshots = new InventorySealSnapshots(null, new ObjectMapper());

    @Test
    void preserveNullsDecodeHistoricalJsonAndRenderNestedIdentifiersAsText() {
        assertThat(snapshots.snapshotJson(null)).isNull();
        var result = snapshots.snapshotJson("""
                {"id":9007199254740993,"actor_id":9,"optional_id":null,"version":3,
                 "detail_json":"{\\"asset_id\\":123}","items":[{"item_id":4}],"legacy_json":{"id":6}}
                """);
        assertThat(result.path("id").isString()).isTrue();
        assertThat(result.path("id").asText()).isEqualTo("9007199254740993");
        assertThat(result.path("actor_id").isString()).isTrue();
        assertThat(result.path("optional_id").isNull()).isTrue();
        assertThat(result.path("version").isIntegralNumber()).isTrue();
        assertThat(result.at("/detail_json/asset_id").isString()).isTrue();
        assertThat(result.at("/items/0/item_id").asText()).isEqualTo("4");
        assertThat(result.at("/legacy_json/id").asText()).isEqualTo("6");
    }

    @Test
    void bothDatabaseTimeRepresentationsUseUtc() {
        Instant time = Instant.parse("2026-01-02T01:02:03Z");
        var row = Map.of("received_at", Timestamp.from(time), "observed_at", LocalDateTime.ofInstant(time, ZoneOffset.UTC));
        Object result = ReflectionTestUtils.invokeMethod(snapshots, "wire", List.of(row));
        assertThat(result).isEqualTo(List.of(Map.of("received_at", time.toString(), "observed_at", time.toString())));
    }
}
