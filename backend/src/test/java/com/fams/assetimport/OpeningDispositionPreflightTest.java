package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OpeningDispositionPreflightTest {
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

    @ParameterizedTest
    @CsvSource({"返厂维修,OTHER,true", "维修中,遗失核销,true", "未知,回收,true", "'',回收,false",
            "在库,回收,false", "在用个人,遗失核销,false", "借出,遗失核销,false", "返厂维修,FACTORY_RETAINED,false"})
    void onlyAllowedDispositionAndOpeningPairsAreAccepted(String original, String method, boolean unsupported) {
        var row = base(original, method);
        var reasons = reasons(row);
        assertThat(reasons.contains("UNSUPPORTED_PRE_SCRAP_STATE")).isEqualTo(unsupported);
        if (original.isBlank()) {
            assertThat(reasons).contains("REQUIRED");
        }
    }

    @ParameterizedTest
    @CsvSource({"-61,true", "-60,false", "0,false", "1,true"})
    void factoryDispositionMustFallBetweenDispatchAndImport(long offset, boolean invalid) {
        var row = base("返厂维修", "FACTORY_DESTROYED");
        row.put("厂家实际处置时刻", NOW.plusSeconds(offset).toString());
        assertThat(reasons(row).contains("INITIAL_FACTORY_DISPOSITION_TIME_INVALID")).isEqualTo(invalid);
    }

    @Test
    void lastSeenCannotPrecedeFactoryDispatchOrFollowConfirmation() {
        var row = base("返厂维修", "遗失核销");
        row.put("最后见到时刻", NOW.minusSeconds(61).toString());
        assertThat(reasons(row)).contains("INITIAL_LOSS_TIME_INVALID");
        row.put("最后见到时刻", NOW.minusSeconds(30).toString());
        row.put("确认遗失时刻", NOW.minusSeconds(31).toString());
        assertThat(reasons(row)).contains("INITIAL_LOSS_TIME_INVALID");
        row.put("确认遗失时刻", NOW.plusSeconds(1).toString());
        assertThat(reasons(row)).contains("INITIAL_LOSS_TIME_INVALID");
        row.put("确认遗失时刻", NOW.toString());
        assertThat(reasons(row)).doesNotContain("INITIAL_LOSS_TIME_INVALID");
    }

    @Test
    void invalidRepairStageImpactAndTimestampsHaveDistinctDiagnostics() {
        var row = base("维修中", "回收");
        row.put("当前维修阶段", "已寄出");
        row.put("影响程度", "EXTREME");
        row.put("故障发生时刻", NOW.toString());
        assertThat(reasons(row)).contains("UNSUPPORTED_INITIAL_REPAIR_STAGE", "INVALID_REPAIR_IMPACT",
                "INITIAL_REPAIR_TIME_ORDER_INVALID");
        row.put("故障发生时刻", "错误时间");
        row.put("接修时刻", NOW.plusNanos(1).toString());
        assertThat(reasons(row).stream().filter("INVALID_INITIAL_REPAIR_TIMESTAMP"::equals)).hasSize(2);
        row.put("当前维修阶段", "移出接修");
        row.put("影响程度", "");
        assertThat(reasons(row)).doesNotContain("UNSUPPORTED_INITIAL_REPAIR_STAGE", "INVALID_REPAIR_IMPACT");
        row.put("报废前状态", "返厂维修");
        row.put("接修位置编码", "L");
        assertThat(reasons(row)).contains("UNSUPPORTED_INITIAL_REPAIR_STAGE");
    }

    private Map<String, String> base(String original, String method) {
        var row = new HashMap<String, String>();
        row.put("资产状态", "待报废");
        row.put("报废前状态", original);
        row.put("建议处置方式", method);
        row.put("维修前状态", "在库");
        row.put("当前维修阶段", "返厂维修".equals(original) ? "已寄出" : "原地维修");
        row.put("影响程度", "LOW");
        row.put("接修时刻", NOW.minusSeconds(120).toString());
        row.put("实际寄出时刻", NOW.minusSeconds(60).toString());
        return row;
    }

    private List<String> reasons(Map<String, String> data) {
        var sheet = new AssetImportWorkbook.Parsed(List.copyOf(data.keySet()),
                List.of(new AssetImportWorkbook.DataRow(2, data)), List.of());
        var catalog = new AssetImportPreflight.Catalog(List.of(), List.of(), List.of(), List.of(),
                List.of(), Set.of(), Set.of());
        return AssetImportPreflight.check(sheet, Map.of(), catalog, NOW).errors().stream()
                .map(AssetImportWorkbook.CellError::reason).toList();
    }
}
