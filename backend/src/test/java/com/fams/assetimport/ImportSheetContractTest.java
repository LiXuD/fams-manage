package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ImportSheetContractTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetImportIntakeRepository intake = mock(AssetImportIntakeRepository.class);
    private final AssetImportCatalogRepository catalog = mock(AssetImportCatalogRepository.class);
    private final AssetImportBatchService service = new AssetImportBatchService(db, intake, catalog,
            json, Clock.systemUTC());

    @Test
    void unreadableWorkbookAndMalformedColumnMappingFailBeforeProcessing() {
        assertThatThrownBy(() -> AssetImportWorkbook.parse("not a workbook".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("ASSET_IMPORT_INVALID_XLSX");
        var sheet = new AssetImportWorkbook.Parsed(List.of("名称"), List.of(), List.of());
        invalid(null, Map.of());
        invalid(sheet, null);
        invalid(sheet, Collections.singletonMap("name", null));
        invalid(sheet, Map.of("name", "不存在"));
        invalid(sheet, Map.of("assetCode", "名称"));
    }

    private void invalid(AssetImportWorkbook.Parsed sheet, Map<String, String> mapping) {
        assertThatThrownBy(() -> AssetImportPreflight.columns(sheet, mapping)).hasMessage("ASSET_IMPORT_MAPPING_INVALID");
    }

    @Test
    void previewCapsDiagnosticsWithoutLosingTotalRowCount() throws IOException {
        var id = UUID.randomUUID();
        byte[] content;
        try (var workbook = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var data = workbook.createSheet("资产");
            data.createRow(0).createCell(0).setCellValue("名称");
            for (int i = 1; i <= 101; i++) {
                data.createRow(i).createCell(0).setCellValue("缺失必填信息");
            }
            workbook.write(bytes);
            content = bytes.toByteArray();
        }
        when(intake.lockPreview(1, id)).thenReturn(
                new AssetImportIntakeRepository.PreviewSource(content, "UPLOADED", 0, "DAILY"));
        when(catalog.snapshot(any(), any())).thenReturn(emptyCatalog());
        var result = service.preview(1, id, 0, Map.of());
        assertThat(result.errors()).hasSize(100);
        assertThat(result.moreErrors()).isTrue();
        assertThat(result.totalRows()).isEqualTo(101);
        assertThat(result.errorRows()).isEqualTo(101);
        assertThat(result.readyRows()).isZero();
        var publication = new AssetImportPublicationService(db, null, null, null, null, null, null, json, Clock.systemUTC());
        Set<String> missing = ReflectionTestUtils.invokeMethod(publication, "identifiers",
                AssetImportWorkbook.parse(content), null);
        assertThat(missing).isEmpty();
    }

    @Test
    void lossAndRepairDatesReportMissingInputsWithoutInventingOrderViolations() {
        var row = new HashMap<>(Map.of("资产状态", "待报废", "报废前状态", "返厂维修", "维修前状态", "在库",
                "建议处置方式", "遗失核销", "最后见到时刻", Instant.EPOCH.toString(), "接修时刻", Instant.EPOCH.toString()));
        assertThat(errors(row)).contains("REQUIRED").doesNotContain("INITIAL_LOSS_TIME_INVALID");
        row.remove("最后见到时刻");
        row.put("确认遗失时刻", Instant.EPOCH.toString());
        assertThat(errors(row)).doesNotContain("INITIAL_LOSS_TIME_INVALID");
        row.put("建议处置方式", "FACTORY_RETAINED");
        row.put("厂家实际处置时刻", Instant.EPOCH.toString());
        assertThat(errors(row)).doesNotContain("INITIAL_FACTORY_DISPOSITION_TIME_INVALID");
        row.put("报废前状态", "维修中");
        row.put("当前维修阶段", "原地维修");
        row.put("故障发生时刻", Instant.EPOCH.toString());
        row.remove("接修时刻");
        assertThat(errors(row)).doesNotContain("INITIAL_REPAIR_TIME_ORDER_INVALID");
    }

    private List<String> errors(Map<String, String> data) {
        var sheet = new AssetImportWorkbook.Parsed(List.copyOf(data.keySet()),
                List.of(new AssetImportWorkbook.DataRow(2, data)), List.of());
        return AssetImportPreflight.check(sheet, Map.of(), emptyCatalog(), Instant.EPOCH)
                .errors().stream().map(AssetImportWorkbook.CellError::reason).toList();
    }

    private AssetImportPreflight.Catalog emptyCatalog() {
        return new AssetImportPreflight.Catalog(List.of(), List.of(), List.of(), List.of(), List.of(), Set.of(), Set.of());
    }
}
