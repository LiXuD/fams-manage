package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class RepairViewNullabilityTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void costRowsKeepNullDistinctFromZeroAndPreserveScale() {
        var empty = RepairViews.factoryQuote(json, Map.of("round_id", 5));
        assertThat(empty.id()).isNull();
        assertThat(empty.amount()).isNull();
        assertThat(empty.evidenceIds()).isNull();
        assertThat(RepairViews.factoryCostFact(json, Map.of("amount", "0.00")).amount()).isEqualTo("0.00");
        var quote = RepairViews.factoryQuote(json, Map.of("amount", new BigDecimal("1E+4")));
        assertThat(quote.amount()).isEqualTo("10000");
    }

    @Test
    void authorizationWithAndWithoutCostCeilingKeepsTheSameKey() {
        var scope = mock(RepairFactoryScopeRepository.Scope.class);
        when(scope.requestedAt()).thenReturn(Instant.EPOCH);
        assertThat(RepairViews.factoryAuthorization(json, scope).orElseThrow()).containsEntry("cost_limit", null);
        when(scope.costLimit()).thenReturn(new BigDecimal("123.40"));
        assertThat(RepairViews.factoryAuthorization(json, scope).orElseThrow()).containsEntry("cost_limit", "123.40");
    }

    @Test
    void absentHistoricalSnapshotsRemainNullWithStringIdentifiers() {
        Map<String, Object> versions = Map.of("id", "8", "repair_id", "9", "before_version", 0, "after_version", 1);
        var decision = RepairViews.decision(json, versions);
        assertThat(decision.id()).isEqualTo("8");
        assertThat(decision.snapshotJson()).isNull();
        assertThat(RepairViews.event(json, versions).detailJson()).isNull();
        var target = RepairViews.approvedTarget(json, Map.of("id", "8", "repair_id", "9", "approved_by", 2));
        assertThat(target.targetJson()).isNull();
        var handover = RepairViews.returnHandover(json, Map.of("id", "8", "repair_id", "9", "round_number", 1,
                "before_asset_version", 0, "delivered_by", 2));
        assertThat(handover.targetSnapshotJson()).isNull();
        var summary = RepairViews.summary(json, Map.of("id", "9", "version", 1, "asset_version", 1,
                "ownership_version", 1));
        assertThat(summary.id()).isEqualTo("9");
    }
}
