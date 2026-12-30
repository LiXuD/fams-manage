package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.Consumer;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class WorkbookLimitsTest {
    @Test
    void fileSheetAndRowLimitsAreCheckedBeforeReadingRows() throws IOException {
        reject(null, "FILE_LIMIT");
        reject(new byte[0], "FILE_LIMIT");
        reject(new byte[AssetImportWorkbook.MAX_BYTES + 1], "FILE_LIMIT");
        reject(book(sheet -> sheet.getWorkbook().setSheetName(0, "其他")), "SHEET_MISSING");
        reject(book(sheet -> sheet.createRow(AssetImportWorkbook.MAX_ROWS + 1)), "ROW_LIMIT");
    }

    @Test
    void missingDuplicateAndComputedHeadersAreInvalid() throws IOException {
        reject(book(sheet -> sheet.createRow(1)), "HEADER_INVALID");
        reject(book(sheet -> sheet.createRow(0)), "HEADER_INVALID");
        reject(book(sheet -> sheet.createRow(0).createCell(64).setCellValue("列")), "HEADER_INVALID");
        reject(book(sheet -> sheet.createRow(0).createCell(1).setCellValue("列")), "HEADER_INVALID");
        reject(book(sheet -> sheet.createRow(0).createCell(0).setCellFormula("1+2")), "HEADER_INVALID");
        reject(book(sheet -> {
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue(" 名称 ");
        }), "HEADER_INVALID");
    }

    @Test
    void sparseRowsKeepOriginalCoordinatesAndReportUnmappedValues() throws IOException {
        var parsed = AssetImportWorkbook.parse(book(sheet -> {
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue("编号");
            sheet.createRow(2).createCell(0).setBlank();
            var data = sheet.createRow(3);
            data.createCell(0).setCellFormula("1+2");
            data.createCell(1).setCellValue("字".repeat(4097));
            data.createCell(3).setCellValue("多余");
            sheet.createRow(4).createCell(0).setCellValue("字".repeat(4096));
        }));
        assertThat(parsed.rows()).extracting(AssetImportWorkbook.DataRow::sheetRow).containsExactly(4, 5);
        assertThat(parsed.errors()).extracting(AssetImportWorkbook.CellError::reason)
                .containsExactly("FORMULA_NOT_ALLOWED", "CELL_TOO_LONG", "UNMAPPED_COLUMN");
        assertThat(parsed.errors()).allMatch(error -> error.sheetRow() == 4);
        assertThat(parsed.errors().getLast().column()).isEqualTo("第4列");
    }

    private byte[] book(Consumer<XSSFSheet> fill) throws IOException {
        try (var workbook = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            fill.accept(workbook.createSheet("资产"));
            workbook.write(bytes);
            return bytes.toByteArray();
        }
    }

    private void reject(byte[] content, String code) {
        assertThatThrownBy(() -> AssetImportWorkbook.parse(content))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("ASSET_IMPORT_" + code);
    }
}
