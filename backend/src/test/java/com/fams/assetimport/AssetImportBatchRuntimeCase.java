package com.fams.assetimport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

@EnabledIfSystemProperty(named = "d6.08.import.runtime", matches = "true")
class AssetImportBatchRuntimeCase {
    @Test
    void mysqlUploadIdempotencyMappedPreviewAndRowReplacement() throws Exception {
        var datasource = new DriverManagerDataSource(System.getenv("D6_08_TEST_DATASOURCE_URL"),
                System.getenv("D6_08_TEST_DATASOURCE_USERNAME"),
                System.getenv("D6_08_TEST_DATASOURCE_PASSWORD"));
        var db = new JdbcTemplate(datasource);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(datasource));
        db.update("INSERT INTO fams_asset_category (id,code,code_normalized,name,status,created_at,updated_at) "
                + "VALUES (1,'CAT-1','CAT-1','Office','ACTIVE',NOW(),NOW())");
        db.update("INSERT INTO fams_warehouse (id,code,code_normalized,name,status,created_at,updated_at) "
                + "VALUES (1,'WH-1','WH-1','Main','ACTIVE',NOW(),NOW())");
        db.update("INSERT INTO fams_location (id,code,code_normalized,name,location_type,warehouse_id,status,"
                + "created_at,updated_at) VALUES (1,'LOC-1','LOC-1','Shelf','BIN',1,'ACTIVE',NOW(),NOW())");
        var firstSeen = Instant.parse("2026-11-09T01:00:00Z");
        var secondSeen = Instant.parse("2026-11-10T01:00:00Z");
        var service = service(db, firstSeen);
        byte[] file = workbook("CAT-1");
        byte[] changed = workbook("UNKNOWN");
        var ticket = tx.execute(status -> service.upload(1, "asset-import-key-0001", file));
        assertEquals(ticket.id(), tx.execute(status -> service.upload(1, "asset-import-key-0001", file)).id());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM fams_asset_import_event "
                + "WHERE action='ASSET_IMPORT_UPLOADED'", Integer.class));
        assertThrows(IllegalStateException.class, () -> tx.execute(status ->
                service.upload(1, "asset-import-key-0001", changed)));
        var preview = tx.execute(status -> service.preview(1, ticket.id(), 0, Map.of()));
        assertEquals(1, preview.readyRows());
        assertEquals(1, preview.errorRows());
        assertEquals(2, preview.totalRows());
        assertEquals(1, preview.version());
        assertEquals("DUPLICATE_ASSET_CODE", preview.errors().getFirst().reason());
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM fams_asset_import_row", Integer.class));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM fams_asset_import_event", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM fams_asset_import_row "
                + "WHERE row_status='READY'", Integer.class));
        var page = tx.execute(status -> service.rows(1, ticket.id(), "ERROR", 1, 20));
        assertEquals(1, page.total());
        assertEquals(3, page.items().getFirst().sheetRow());
        assertEquals("DUPLICATE_ASSET_CODE", page.items().getFirst().errors().get(0).get("reason").asText());
        String issueSql = """
                SELECT id,first_seen_at,due_at,resolved_at FROM fams_initial_import_issue
                WHERE batch_id=? AND sheet_row=?
                """;
        String batchId = ticket.id().toString();
        var originalIssue = db.queryForMap(issueSql, batchId, 3);
        assertEquals(LocalDateTime.ofInstant(firstSeen, ZoneOffset.UTC), originalIssue.get("first_seen_at"));
        assertEquals(LocalDateTime.parse("2026-11-16T16:00:00"), originalIssue.get("due_at"));
        assertThrows(IllegalStateException.class, () -> tx.execute(status ->
                service.preview(1, ticket.id(), 0, Map.of())));
        var later = service(db, secondSeen);
        var repeated = tx.execute(status -> later.preview(1, ticket.id(), 1, Map.of()));
        assertEquals(2, repeated.version());
        assertEquals(originalIssue, db.queryForMap(issueSql, batchId, 3));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM fams_asset_import_event", Integer.class));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM fams_asset_import_row", Integer.class));
        assertThrows(IllegalStateException.class, () -> tx.execute(status ->
                service.preview(2, ticket.id(), 2, Map.of())));

        var allInvalid = tx.execute(status -> service.upload(1, "asset-import-key-0002", changed));
        var needsReview = tx.execute(status -> service.preview(1, allInvalid.id(), 0, Map.of()));
        assertEquals(0, needsReview.readyRows());
        assertEquals(2, needsReview.errorRows());
        var before = db.queryForMap(issueSql, allInvalid.id().toString(), 2);
        db.update("INSERT INTO fams_asset_category (id,code,code_normalized,name,status,created_at,updated_at)"
                + " VALUES (2,'UNKNOWN','UNKNOWN','Supplied category','ACTIVE',NOW(3),NOW(3))");
        tx.executeWithoutResult(status -> {
            later.preview(1, allInvalid.id(), 1, Map.of());
            status.setRollbackOnly();
        });
        assertEquals(before, db.queryForMap(issueSql, allInvalid.id().toString(), 2));
        var corrected = tx.execute(status -> later.preview(1, allInvalid.id(), 1, Map.of()));
        assertEquals(1, corrected.readyRows());
        var resolved = db.queryForMap(issueSql, allInvalid.id().toString(), 2);
        assertEquals(before.get("id"), resolved.get("id"));
        assertEquals(LocalDateTime.ofInstant(firstSeen, ZoneOffset.UTC), resolved.get("first_seen_at"));
        assertEquals(LocalDateTime.ofInstant(secondSeen, ZoneOffset.UTC), resolved.get("resolved_at"));
        assertEquals("PREVIEWED", db.queryForObject("SELECT batch_status FROM fams_asset_import_batch WHERE id=?",
                String.class, allInvalid.id().toString()));
    }

    private AssetImportBatchService service(JdbcTemplate db, Instant now) {
        return new AssetImportBatchService(db, new AssetImportIntakeRepository(db), new AssetImportCatalogRepository(db),
                new ObjectMapper(), Clock.fixed(now, ZoneOffset.UTC));
    }

    private byte[] workbook(String category) throws Exception {
        try (var input = new ByteArrayInputStream(AssetImportWorkbook.template());
                var workbook = new XSSFWorkbook(input); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.getSheet("资产");
            for (int index = 1; index <= 2; index++) {
                var row = sheet.createRow(index);
                row.createCell(0).setCellValue("A-100");
                row.createCell(1).setCellValue("Desk " + index);
                row.createCell(2).setCellValue(category);
                row.createCell(3).setCellValue("ROOT");
                row.createCell(4).setCellValue("M1");
                row.createCell(5).setCellValue("piece");
                row.createCell(7).setCellValue("在库");
                row.createCell(8).setCellValue("WH-1");
                row.createCell(9).setCellValue("LOC-1");
            }
            workbook.write(output);
            return output.toByteArray();
        }
    }
}
