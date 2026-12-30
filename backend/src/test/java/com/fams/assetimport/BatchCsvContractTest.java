package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import tools.jackson.databind.ObjectMapper;

class BatchCsvContractTest {
    @Test
    void multipleProblemsKeepColumnAlignmentAndDoNotRepeatSourceCells() throws Exception {
        var db = mock(JdbcTemplate.class);
        var intake = mock(AssetImportIntakeRepository.class);
        var batch = UUID.randomUUID();
        var template = AssetImportWorkbook.template(AssetImportMode.DAILY);
        when(intake.findReportSource(1, batch)).thenReturn(
                new AssetImportIntakeRepository.ReportSource("PUBLISHED", template));
        var result = mock(ResultSet.class);
        when(result.getInt("sheet_row")).thenReturn(2, 2, 3);
        when(result.getString("row_status")).thenReturn("ERROR", "READY");
        when(result.getString("source_json")).thenReturn("{\"名称\":\"桌子\"}", "{}");
        when(result.getString("asset_code")).thenReturn(null, "A01");
        when(result.getString("errors_json")).thenReturn("""
                [{"column":"名称","original":"=1","reason":"INVALID"},
                 {"column":"编号","original":"-1","reason":"UNKNOWN"}]
                """, "[]");
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            handler.processRow(result);
            handler.processRow(result);
            return null;
        }).when(db).query(contains("fams_asset_import_row"), any(RowCallbackHandler.class), eq(batch.toString()));
        var service = new AssetImportBatchService(db, intake, null, new ObjectMapper(), Clock.systemUTC());
        String csv = new String(service.finalReport(1, batch), StandardCharsets.UTF_8);
        var lines = csv.lines().toList();
        assertThat(lines).hasSize(4);
        int width = lines.getFirst().split(",", -1).length;
        assertThat(lines).allMatch(line -> line.split(",", -1).length == width);
        assertThat(lines.get(1)).contains("桌子", "'=1", "INVALID");
        assertThat(lines.get(2)).startsWith("资产,2,错误").contains("'-1", "UNKNOWN").doesNotContain("桌子");
        assertThat(lines.get(3)).startsWith("资产,3,正确").endsWith("\"A01\",,,");
    }
}
