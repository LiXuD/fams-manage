package com.fams.assetimport;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Reads only bounded, literal XLSX cells; reference and business checks belong to the preflight service. */
public final class AssetImportWorkbook {
    public static final int MAX_BYTES = 20 * 1024 * 1024;
    public static final int MAX_ROWS = 20_000;
    private static final int MAX_COLUMNS = 64;
    private static final int MAX_CELL_LENGTH = 4_096;
    private static final List<String> TEMPLATE_COLUMNS = List.of("资产编码", "名称", "分类编码", "所属组织编码",
            "型号", "单位", "序列号", "资产状态", "仓库编码", "位置编码", "使用组织编码", "使用人编号",
            "借出日期", "预计归还日", "报废前状态", "报废原因", "报废前现状", "建议处置方式",
            "维修前状态", "当前维修阶段", "维修故障", "影响程度", "故障发生时刻", "接修时刻", "接修位置编码",
            "维修承接依据", "厂家名称", "厂家联系人", "厂家联系电话", "厂家实物去向", "实际寄出时刻", "寄出依据",
            "预计收回日期", "返厂费用规则", "返厂费用限额", "当前返厂轮次",
            "最后见到时刻", "最后见到地点", "确认遗失时刻", "遗失责任依据", "厂家实际处置时刻", "厂家处置凭证");

    /**
     * Per-cell rejection: sheet name, 1-based sheet row, column label, the original cell value
     * and a machine-readable reason code such as FORMULA_NOT_ALLOWED or CELL_TOO_LONG.
     */
    public record CellError(String sheet, int sheetRow, String column, String original, String reason) {
        /**
         * Convenience constructor for errors on the asset sheet.
         *
         * @param sheetRow 1-based row number in the asset sheet
         * @param column column label of the offending cell
         * @param original original cell value as read
         * @param reason machine-readable rejection reason
         */
        public CellError(int sheetRow, String column, String original, String reason) {
            this("资产", sheetRow, column, original, reason);
        }
    }
    /** One populated sheet row: its 1-based sheet row number and the column-to-text values. */
    public record DataRow(int sheetRow, Map<String, String> values) {
        /** Defensively copies the value map so a parsed row cannot be mutated afterwards. */
        public DataRow { values = Map.copyOf(values); }
    }
    /**
     * Parse outcome of the whole workbook: sheet headers, the populated rows and structural cell
     * errors found while reading (formulas, oversized cells, unmapped extra columns).
     */
    public record Parsed(List<String> columns, List<DataRow> rows, List<CellError> errors) {
        /** Defensively copies all lists so a parse result cannot be mutated afterwards. */
        public Parsed {
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
            errors = List.copyOf(errors);
        }
    }

    private AssetImportWorkbook() { }

    /** Distinguish sheet validation errors from parser exceptions that also extend IllegalArgumentException. */
    private static final class SheetValidationException extends IllegalArgumentException {
        private SheetValidationException(String code) {
            super(code);
        }
    }

    /**
     * Parses the asset sheet of an XLSX upload into literal cell text. Enforces the size, row
     * and header limits, skips fully blank rows and records formula, oversized-cell and
     * unmapped-column problems as cell errors instead of failing the whole parse.
     *
     * @param content raw workbook bytes
     * @return headers, populated rows and structural cell errors
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_FILE_LIMIT} for an empty or
     *         oversized file, {@code ASSET_IMPORT_SHEET_MISSING} without the asset sheet,
     *         {@code ASSET_IMPORT_ROW_LIMIT} beyond the row cap,
     *         {@code ASSET_IMPORT_HEADER_INVALID} for a broken header row, or
     *         {@code ASSET_IMPORT_INVALID_XLSX} when the bytes are not a readable workbook
     */
    public static Parsed parse(byte[] content) {
        if (content == null || content.length == 0 || content.length > MAX_BYTES) {
            throw new IllegalArgumentException("ASSET_IMPORT_FILE_LIMIT");
        }
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            Sheet sheet = workbook.getSheet("资产");
            if (sheet == null) {
                throw new SheetValidationException("ASSET_IMPORT_SHEET_MISSING");
            }
            if (sheet.getLastRowNum() > MAX_ROWS) {
                throw new SheetValidationException("ASSET_IMPORT_ROW_LIMIT");
            }
            var formatter = new DataFormatter(Locale.ROOT);
            List<String> columns = readColumns(sheet.getRow(0), formatter);
            List<DataRow> rows = new ArrayList<>();
            List<CellError> errors = new ArrayList<>();
            for (int index = 1; index <= sheet.getLastRowNum(); index++) {
                readRow(sheet.getRow(index), index + 1, columns, formatter, rows, errors);
            }
            return new Parsed(List.copyOf(columns), List.copyOf(rows), List.copyOf(errors));
        } catch (SheetValidationException validation) {
            throw validation;
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException("ASSET_IMPORT_INVALID_XLSX", failure);
        }
    }

    /**
     * Builds the downloadable empty template: the asset sheet with the canonical header row plus
     * an instruction sheet describing the fill-in rules and limits.
     *
     * @return template workbook bytes
     * @throws IllegalStateException with code {@code ASSET_IMPORT_TEMPLATE_FAILED} when writing
     *         the workbook to memory fails
     */
    public static byte[] template() {
        return template(AssetImportMode.INITIAL);
    }

    static byte[] template(AssetImportMode mode) {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("资产");
            var header = sheet.createRow(0);
            var columns = mode == AssetImportMode.DAILY ? TEMPLATE_COLUMNS.subList(0, 10) : TEMPLATE_COLUMNS;
            for (int index = 0; index < columns.size(); index++) {
                header.createCell(index).setCellValue(columns.get(index));
            }
            var help = workbook.createSheet("填写说明");
            help.createRow(0).createCell(0).setCellValue("请在资产页表头下填写数据，不依赖隐藏列。");
            help.createRow(1).createCell(0).setCellValue("分类、组织、仓库、位置和人员优先填写唯一编码。");
            help.createRow(2).createCell(0).setCellValue("示例：A-001 / 办公桌 / CAT-01 / ORG-01 / M1 / 台。");
            help.createRow(3).createCell(0).setCellValue("单文件最多 20,000 行、20 MB；公式单元格不能导入。");
            if (mode == AssetImportMode.DAILY) {
                help.createRow(4).createCell(0).setCellValue("日常建卡仅允许待入库，仓库和库位必填。");
                workbook.write(output);
                return output.toByteArray();
            }
            help.createRow(4).createCell(0).setCellValue("资产状态：在库、在用个人、在用公用、借出、维修中、返厂维修或待报废；预检将逐行报告错误。");
            help.createRow(5).createCell(0).setCellValue("借出须填写使用人、当前位置、借出日期、预计归还日（YYYY-MM-DD）；历史逾期允许导入。");
            help.createRow(6).createCell(0).setCellValue(
                    "待报废须填写报废前状态（在库/在用个人/在用公用/维修中）、完整保管快照、报废原因、报废前现状与建议处置方式。维修中来源还须填写维修承接资料。");
            help.createRow(7).createCell(0).setCellValue("待报废发布只建立待管理员确认的期初报废申请与资产锁，不等于批准报废。");
            help.createRow(8).createCell(0).setCellValue(
                    "维修中填写维修前状态与保管快照、原借用资料（如有）、原地维修或移出接修、故障、影响程度 LOW/MEDIUM/HIGH、实际时间和承接依据；移出接修须填接修位置。");
            help.createRow(9).createCell(0).setCellValue(
                    "返厂维修填写阶段已寄出、当前返厂轮次、厂家、联系人、联系电话、厂家实物去向、实际寄出时刻、寄出依据和预计收回日期；费用规则 "
                    + "NO_COST/LIMITED/UNLIMITED，LIMITED 填正金额。");
            help.createRow(10).createCell(0).setCellValue(
                    "维修时刻用含时区的文本，例如 2026-09-12T09:30:00+08:00；预计收回日期用 YYYY-MM-DD。");
            help.createRow(11).createCell(0).setCellValue("遗失核销填写报废前保管状态（含借出）、最后见到时刻及地点、确认遗失时刻及责任依据；借出须填写原借用资料。");
            help.createRow(12).createCell(0).setCellValue("返厂资产确认遗失时，报废前状态填返厂维修、建议处置方式填遗失核销。保留维修与寄出资料，最后见到时刻不得早于寄出时刻。");
            help.createRow(13).createCell(0).setCellValue(
                    "厂家已收旧或销毁时，报废前状态填返厂维修，建议处置方式填 FACTORY_RETAINED 或 FACTORY_DESTROYED，并填写实际处置时刻与厂家凭证。");
            workbook.write(output);
            return output.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("ASSET_IMPORT_TEMPLATE_FAILED", failure);
        }
    }

    /**
     * Spreadsheet-injection guard for exported values: a value whose first non-blank character
     * could start a formula is prefixed with a quote so downstream spreadsheet applications
     * render it as text.
     *
     * @param value raw cell value; null is exported as an empty string
     * @return the value, quoted when it starts with a formula-triggering character
     */
    public static String safeExportCell(String value) {
        if (value == null) { return ""; }
        String leading = value.stripLeading();
        if (!leading.isEmpty() && "=+-@".indexOf(leading.charAt(0)) >= 0) {
            return "'" + value;
        }
        return value;
    }

    private static List<String> readColumns(Row header, DataFormatter formatter) {
        if (header == null || header.getLastCellNum() < 1 || header.getLastCellNum() > MAX_COLUMNS) {
            throw new SheetValidationException("ASSET_IMPORT_HEADER_INVALID");
        }
        List<String> columns = new ArrayList<>();
        var seen = new HashSet<String>();
        for (int index = 0; index < header.getLastCellNum(); index++) {
            Cell cell = header.getCell(index);
            if (cell != null && cell.getCellType() == CellType.FORMULA) {
                throw new SheetValidationException("ASSET_IMPORT_HEADER_INVALID");
            }
            String name = text(cell, formatter).strip();
            if (name.isEmpty() || !seen.add(name)) {
                throw new SheetValidationException("ASSET_IMPORT_HEADER_INVALID");
            }
            columns.add(name);
        }
        return columns;
    }

    private static void readRow(Row row, int sheetRow, List<String> columns, DataFormatter formatter,
            List<DataRow> rows, List<CellError> errors) {
        if (row == null) { return; }
        Map<String, String> values = new LinkedHashMap<>();
        boolean populated = false;
        for (int index = 0; index < columns.size(); index++) {
            Cell cell = row.getCell(index);
            String value = text(cell, formatter);
            if (!value.isBlank()) { populated = true; }
            if (cell != null && cell.getCellType() == CellType.FORMULA) {
                errors.add(new CellError(sheetRow, columns.get(index), value, "FORMULA_NOT_ALLOWED"));
            } else if (value.length() > MAX_CELL_LENGTH) {
                errors.add(new CellError(sheetRow, columns.get(index), value, "CELL_TOO_LONG"));
            }
            values.put(columns.get(index), value);
        }
        if (row.getLastCellNum() > columns.size()) {
            for (int index = columns.size(); index < row.getLastCellNum(); index++) {
                String extra = text(row.getCell(index), formatter);
                if (!extra.isBlank()) {
                    populated = true;
                    errors.add(new CellError(sheetRow, "第" + (index + 1) + "列", extra, "UNMAPPED_COLUMN"));
                }
            }
        }
        if (populated) {
            rows.add(new DataRow(sheetRow, Collections.unmodifiableMap(values)));
        }
    }

    private static String text(Cell cell, DataFormatter formatter) {
        if (cell == null || cell.getCellType() == CellType.BLANK) { return ""; }
        if (cell.getCellType() == CellType.FORMULA) { return "=" + cell.getCellFormula(); }
        return formatter.formatCellValue(cell);
    }
}
