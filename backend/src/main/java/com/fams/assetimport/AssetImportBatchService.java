package com.fams.assetimport;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Owns the immutable source and replaceable preflight snapshot; confirmation is a separate transition. */
@Service
@Profile("fams-product")
public class AssetImportBatchService {
    /** Batch handle returned to the owner: id, lifecycle status, preview version and mapping. */
    public record Ticket(UUID id, String status, long previewVersion, JsonNode mapping,
                         @JsonInclude(JsonInclude.Include.NON_NULL) AssetImportMode importMode) {
        /** Existing initialization tickets omit the mode on the wire. */
        public Ticket(UUID id, String status, long previewVersion, JsonNode mapping) {
            this(id, status, previewVersion, mapping, null);
        }

        static Ticket withMode(UUID id, String status, long version, JsonNode mapping, AssetImportMode mode) {
            return mode == AssetImportMode.INITIAL ? new Ticket(id, status, version, mapping)
                    : new Ticket(id, status, version, mapping, mode);
        }
    }
    /**
     * Preflight summary produced by a preview run: row counters plus at most the first 100 cell
     * errors, with {@code moreErrors} signalling that the error list was truncated.
     */
    public record Preview(UUID id, long version, int totalRows, int readyRows, int errorRows,
                          List<AssetImportWorkbook.CellError> errors, boolean moreErrors) {
        /** Defensively copies the error list so a published preview cannot be mutated. */
        public Preview { errors = List.copyOf(errors); }
    }
    /** One persisted preview row: sheet position, READY/ERROR status, source and resolved JSON. */
    public record PreviewRow(int sheetRow, String status, JsonNode source,
                             JsonNode resolved, JsonNode errors) { }
    /** Page of persisted preview rows ordered by sheet row, with the unfiltered total count. */
    public record RowPage(int total, List<PreviewRow> items) {
        /** Defensively copies the item list so a published page cannot be mutated. */
        public RowPage { items = List.copyOf(items); }
    }
    /** Workbook header list used to drive the column-mapping step. */
    public record ColumnList(List<String> columns) {
        /** Defensively copies the column list so a published header set cannot be mutated. */
        public ColumnList { columns = List.copyOf(columns); }
    }

    private static final int ROW_BATCH = 500;
    private final JdbcTemplate db;
    private final AssetImportIntakeRepository intake;
    private final AssetImportCatalogRepository catalog;
    private final ObjectMapper json;
    private final Clock clock;

    /**
     * Wires the service to its persistence, catalog, JSON and clock collaborators.
     *
     * @param db JDBC template for the batch, row and event tables
     * @param intake fixed upload, preview and workflow reads
     * @param catalog duplicate-check snapshot source for asset codes and serial numbers
     * @param json mapper used to persist and project mapping/source/resolved JSON
     * @param clock timestamp source for audit events
     */
    public AssetImportBatchService(JdbcTemplate db, AssetImportIntakeRepository intake, AssetImportCatalogRepository catalog,
            ObjectMapper json, Clock clock) {
        this.db = db;
        this.intake = intake;
        this.catalog = catalog;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Registers an uploaded workbook as an import batch, keyed by (actor, uploadKey) for
     * idempotent retries: a replay with byte-identical content returns the existing ticket, while
     * different content under the same key is a conflict. The workbook is parse-validated and the
     * actor row is locked before anything is stored.
     *
     * @param actorId owning account id, locked FOR UPDATE during registration
     * @param uploadKey client-chosen idempotency key, 16-128 printable ASCII characters
     * @param xlsx raw workbook bytes, stored verbatim as the immutable import source
     * @return ticket of the created or replayed batch with status UPLOADED on first upload
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for a bad
     *         actor id or upload key, or {@code ASSET_IMPORT_INVALID_XLSX} when parsing fails
     * @throws IllegalStateException with code {@code ASSET_IMPORT_UPLOAD_CONFLICT} when the key
     *         was already used with different content
     */
    @Transactional
    public Ticket upload(long actorId, String uploadKey, byte[] xlsx) {
        return upload(actorId, uploadKey, xlsx, AssetImportMode.INITIAL);
    }

    /** Registers a workbook for the selected immutable import workflow. */
    @Transactional
    public Ticket upload(long actorId, String uploadKey, byte[] xlsx, AssetImportMode mode) {
        if (actorId < 1 || uploadKey == null || uploadKey.length() < 16 || uploadKey.length() > 128
                || !uploadKey.matches("[\\x21-\\x7e]+") || mode == null) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        AssetImportWorkbook.parse(xlsx);
        String digest = sha256(xlsx);
        if (!intake.lockUploadActor(actorId)) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        var row = intake.lockUpload(actorId, uploadKey);
        if (row != null) {
            if (!digest.equals(row.sourceSha256()) || !mode.name().equals(row.importMode())) {
                throw new IllegalStateException("ASSET_IMPORT_UPLOAD_CONFLICT");
            }
            return Ticket.withMode(UUID.fromString(row.id()), row.batchStatus(), row.previewVersion(),
                    jsonOrNull(row.mappingJson()), mode);
        }
        UUID id = UUID.randomUUID();
        var now = Timestamp.from(clock.instant());
        db.update("INSERT INTO fams_asset_import_batch (id,actor_account_id,upload_key,source_sha256,"
                + "source_bytes,source_xlsx,created_at,updated_at,import_mode) VALUES (?,?,?,?,?,?,?,?,?)",
                id.toString(), actorId, uploadKey, digest, xlsx.length, xlsx, now, now, mode.name());
        db.update("INSERT INTO fams_asset_import_event (batch_id,actor_account_id,action,detail_json,occurred_at) "
                + "VALUES (?,?,'ASSET_IMPORT_UPLOADED',?,?)", id.toString(), actorId,
                toJson(Map.of("sourceBytes", xlsx.length)), now);
        return Ticket.withMode(id, "UPLOADED", 0, null, mode);
    }

    /**
     * Loads the caller's own ticket for a batch; batches of other actors are reported as not
     * found so ownership is not disclosed.
     *
     * @param actorId owning account id
     * @param batchId batch to load
     * @return current ticket with status, preview version and stored mapping
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for a bad
     *         actor id or null batch id
     * @throws IllegalStateException with code {@code ASSET_IMPORT_NOT_FOUND} when the actor owns
     *         no such batch
     */
    @Transactional(readOnly = true)
    public Ticket get(long actorId, UUID batchId) {
        if (actorId < 1 || batchId == null) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        var row = intake.findTicket(actorId, batchId);
        if (row == null) { throw new IllegalStateException("ASSET_IMPORT_NOT_FOUND"); }
        return Ticket.withMode(batchId, row.batchStatus(), row.previewVersion(), jsonOrNull(row.mappingJson()),
                AssetImportMode.valueOf(row.importMode()));
    }

    /**
     * Re-parses the stored workbook and returns its sheet headers for the column-mapping step.
     *
     * @param actorId owning account id
     * @param batchId batch whose source workbook is read
     * @return ordered header list of the first sheet
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for a bad
     *         actor id or null batch id
     * @throws IllegalStateException with code {@code ASSET_IMPORT_NOT_FOUND} when the actor owns
     *         no such batch
     */
    @Transactional(readOnly = true)
    public ColumnList columns(long actorId, UUID batchId) {
        if (actorId < 1 || batchId == null) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        byte[] workbook = intake.findWorkbook(actorId, batchId);
        if (workbook == null) { throw new IllegalStateException("ASSET_IMPORT_NOT_FOUND"); }
        return new ColumnList(AssetImportWorkbook.parse(workbook).columns());
    }

    /**
     * Runs the preflight against the selected column mapping and replaces the persisted preview
     * rows. Requires the batch to be in UPLOADED or PREVIEWED state with no live review, and the
     * caller to present the current preview version (optimistic concurrency). The stored mapping
     * and counters are updated and the preview version is incremented.
     *
     * @param actorId owning account id
     * @param batchId batch to preview
     * @param expectedVersion preview version the client last saw; must match the stored version
     * @param selectedColumns column mapping chosen by the caller, keyed by canonical field
     * @return preflight summary with row counters and at most the first 100 cell errors
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for a bad
     *         actor id, null batch id or negative expected version
     * @throws IllegalStateException with code {@code ASSET_IMPORT_NOT_FOUND} when unowned,
     *         {@code ASSET_IMPORT_LOCKED} when the batch left the previewable states,
     *         {@code ASSET_IMPORT_REVIEW_LOCKED} while a non-rejected review exists, or
     *         {@code ASSET_IMPORT_VERSION_CONFLICT} on a stale expected version
     */
    @Transactional
    public Preview preview(long actorId, UUID batchId, long expectedVersion,
            Map<String, String> selectedColumns) {
        if (actorId < 1 || batchId == null || expectedVersion < 0) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        var batch = intake.lockPreview(actorId, batchId);
        if (batch == null) { throw new IllegalStateException("ASSET_IMPORT_NOT_FOUND"); }
        if (!Set.of("UPLOADED", "PREVIEWED").contains(batch.batchStatus())) {
            throw new IllegalStateException("ASSET_IMPORT_LOCKED");
        }
        String reviewStatus = intake.findReviewStatus(batchId);
        if (reviewStatus != null && !"REJECTED".equals(reviewStatus)) {
            throw new IllegalStateException("ASSET_IMPORT_REVIEW_LOCKED");
        }
        if (batch.previewVersion() != expectedVersion) {
            throw new IllegalStateException("ASSET_IMPORT_VERSION_CONFLICT");
        }
        var parsed = AssetImportWorkbook.parse(batch.sourceXlsx());
        Map<String, String> mapping = AssetImportPreflight.columns(parsed, selectedColumns);
        Set<String> assetCodes = identifiers(parsed, mapping.get("assetCode"));
        Set<String> serials = identifiers(parsed, mapping.get("serialNumber"));
        var observed = clock.instant();
        var mode = AssetImportMode.valueOf(batch.importMode());
        var result = AssetImportPreflight.check(parsed, selectedColumns, catalog.snapshot(assetCodes, serials),
                observed, mode);
        persistRows(batchId, parsed, result);
        if (mode == AssetImportMode.INITIAL) {
            var calendar = InitialImportCalendar.read(json, intake.currentCalendarSnapshot());
            intake.reconcileInitialIssues(batchId, Timestamp.from(observed), calendar.snapshot().toString(),
                    Timestamp.from(calendar.dueAt(observed)));
        }
        long version = batch.previewVersion() + 1;
        int total = parsed.rows().size();
        int ready = result.ready().size();
        int error = total - ready;
        db.update("UPDATE fams_asset_import_batch SET batch_status='PREVIEWED',mapping_json=?,"
                + "preview_version=?,total_rows=?,ready_rows=?,error_rows=?,updated_at=? WHERE id=?",
                toJson(mapping), version, total, ready, error, Timestamp.from(observed), batchId.toString());
        db.update("INSERT INTO fams_asset_import_event (batch_id,actor_account_id,action,detail_json,occurred_at) "
                + "VALUES (?,?,'ASSET_IMPORT_PREVIEWED',?,?)", batchId.toString(), actorId,
                toJson(Map.of("version", version, "totalRows", total, "readyRows", ready,
                        "errorRows", error)), Timestamp.from(observed));
        return new Preview(batchId, version, total, ready, error,
                result.errors().stream().limit(100).toList(), result.errors().size() > 100);
    }

    /**
     * Pages the persisted preview rows of a batch ordered by sheet row, optionally filtered to
     * READY or ERROR rows.
     *
     * @param actorId owning account id
     * @param batchId batch whose rows are read
     * @param status optional row-status filter; null returns all rows
     * @param page 1-based page number
     * @param pageSize page size, at most 200
     * @return page of rows plus the total count under the same filter
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for bad
     *         paging arguments or an unknown status filter
     * @throws IllegalStateException with code {@code ASSET_IMPORT_NOT_FOUND} when the actor owns
     *         no such batch
     */
    @Transactional(readOnly = true)
    public RowPage rows(long actorId, UUID batchId, String status, int page, int pageSize) {
        if (actorId < 1 || batchId == null || page < 1 || pageSize < 1 || pageSize > 200
                || page - 1 > Integer.MAX_VALUE / pageSize
                || (status != null && !Set.of("READY", "ERROR").contains(status))) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        Integer owned = db.queryForObject("SELECT COUNT(*) FROM fams_asset_import_batch "
                + "WHERE id=? AND actor_account_id=?", Integer.class, batchId.toString(), actorId);
        if (owned == null || owned == 0) { throw new IllegalStateException("ASSET_IMPORT_NOT_FOUND"); }
        String filter = status == null ? "" : " AND row_status=?";
        Object[] parameters = status == null ? new Object[] {batchId.toString()}
                : new Object[] {batchId.toString(), status};
        int total = java.util.Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_asset_import_row WHERE batch_id=?"
                        + filter, Integer.class, parameters));
        List<PreviewRow> items = db.query("SELECT sheet_row,row_status,source_json,resolved_json,errors_json "
                + "FROM fams_asset_import_row WHERE batch_id=?" + filter
                + " ORDER BY sheet_row LIMIT ? OFFSET ?", (result, index) -> new PreviewRow(
                        result.getInt("sheet_row"), result.getString("row_status"),
                        json.readTree(result.getString("source_json")),
                        jsonOrNull(result.getString("resolved_json")),
                        jsonOrNull(result.getString("errors_json"))),
                append(parameters, pageSize, (page - 1) * pageSize));
        return new RowPage(total, items);
    }

    /**
     * Builds the BOM-prefixed UTF-8 CSV preflight report covering every persisted row with its
     * source values and per-error detail lines. Available from PREVIEWED through ROLLED_BACK.
     *
     * @param actorId owning account id
     * @param batchId batch to report on
     * @return CSV report bytes
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for a bad
     *         actor id or null batch id
     * @throws IllegalStateException with code {@code ASSET_IMPORT_NOT_FOUND} when unowned, or
     *         {@code ASSET_IMPORT_LOCKED} before any preview ran
     */
    @Transactional(readOnly = true)
    public byte[] preflightReport(long actorId, UUID batchId) {
        return report(actorId, batchId, false);
    }

    /**
     * Builds the final CSV report including the published asset codes, restricted to batches
     * that reached PUBLISHED or ROLLED_BACK so the publication outcome is stable.
     *
     * @param actorId owning account id
     * @param batchId batch to report on
     * @return CSV report bytes
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_REQUEST_INVALID} for a bad
     *         actor id or null batch id
     * @throws IllegalStateException with code {@code ASSET_IMPORT_NOT_FOUND} when unowned, or
     *         {@code ASSET_IMPORT_LOCKED} unless the batch is published or rolled back
     */
    @Transactional(readOnly = true)
    public byte[] finalReport(long actorId, UUID batchId) {
        return report(actorId, batchId, true);
    }

    private byte[] report(long actorId, UUID batchId, boolean publishedOnly) {
        if (actorId < 1 || batchId == null) {
            throw new IllegalArgumentException("ASSET_IMPORT_REQUEST_INVALID");
        }
        var batch = intake.findReportSource(actorId, batchId);
        if (batch == null) { throw new IllegalStateException("ASSET_IMPORT_NOT_FOUND"); }
        String status = batch.batchStatus();
        if (publishedOnly ? !Set.of("PUBLISHED", "ROLLED_BACK").contains(status)
                : !Set.of("PREVIEWED", "QUEUED", "PUBLISHING", "PUBLISHED", "FAILED", "ROLLED_BACK")
                        .contains(status)) {
            throw new IllegalStateException("ASSET_IMPORT_LOCKED");
        }
        List<String> headers = AssetImportWorkbook.parse(batch.sourceXlsx()).columns();
        StringBuilder csv = new StringBuilder("\uFEFF");
        csv.append("工作表,Excel 行,预检状态");
        for (String header : headers) { csv.append(',').append(csvCell(header)); }
        csv.append(",成功资产编码,错误列,原值,原因\r\n");
        db.query("SELECT r.sheet_row,r.row_status,r.source_json,r.errors_json,p.asset_code "
                + "FROM fams_asset_import_row r LEFT JOIN fams_asset_import_publication p "
                + "ON p.batch_id=r.batch_id AND p.sheet_row=r.sheet_row "
                + "WHERE r.batch_id=? ORDER BY r.sheet_row", result -> {
                    JsonNode source = json.readTree(result.getString("source_json"));
                    JsonNode errors = jsonOrNull(result.getString("errors_json"));
                    csv.append("资产,").append(result.getInt("sheet_row")).append(',')
                            .append("READY".equals(result.getString("row_status")) ? "正确" : "错误");
                    for (String header : headers) {
                        csv.append(',').append(csvCell(source.path(header).asText("")));
                    }
                    csv.append(',').append(csvCell(result.getString("asset_code")));
                    if (errors == null || errors.isEmpty()) {
                        csv.append(",,,\r\n");
                    } else {
                        for (int index = 0; index < errors.size(); index++) {
                            JsonNode error = errors.get(index);
                            if (index > 0) {
                                csv.append("资产,").append(result.getInt("sheet_row")).append(",错误");
                                for (int column = 0; column <= headers.size(); column++) { csv.append(','); }
                            }
                            csv.append(',').append(csvCell(error.path("column").asText("")))
                                    .append(',').append(csvCell(error.path("original").asText("")))
                                    .append(',').append(csvCell(error.path("reason").asText("")))
                                    .append("\r\n");
                        }
                    }
                }, batchId.toString());
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private String csvCell(String value) {
        return "\"" + AssetImportWorkbook.safeExportCell(value).replace("\"", "\"\"") + "\"";
    }

    private Set<String> identifiers(AssetImportWorkbook.Parsed parsed, String column) {
        if (column == null) { return Set.of(); }
        Set<String> identifiers = new HashSet<>();
        for (var row : parsed.rows()) {
            String value = row.values().get(column).strip();
            if (!value.isEmpty()) { identifiers.add(value); }
        }
        return identifiers;
    }

    private void persistRows(UUID batchId, AssetImportWorkbook.Parsed parsed, AssetImportPreflight.Result result) {
        Map<Integer, AssetImportPreflight.ReadyRow> ready = new HashMap<>();
        for (var row : result.ready()) { ready.put(row.sheetRow(), row); }
        Map<Integer, List<AssetImportWorkbook.CellError>> errors = new HashMap<>();
        for (var error : result.errors()) {
            errors.computeIfAbsent(error.sheetRow(), ignored -> new ArrayList<>()).add(error);
        }
        db.update("DELETE FROM fams_asset_import_row WHERE batch_id=?", batchId.toString());
        for (int offset = 0; offset < parsed.rows().size(); offset += ROW_BATCH) {
            List<AssetImportWorkbook.DataRow> rows = parsed.rows().subList(offset,
                    Math.min(parsed.rows().size(), offset + ROW_BATCH));
            db.batchUpdate("INSERT INTO fams_asset_import_row (batch_id,sheet_row,source_json,resolved_json,"
                    + "errors_json,row_status) VALUES (?,?,?,?,?,?)", new BatchPreparedStatementSetter() {
                        @Override
                        public void setValues(java.sql.PreparedStatement statement, int index)
                                throws java.sql.SQLException {
                            var row = rows.get(index);
                            var resolved = ready.get(row.sheetRow());
                            statement.setString(1, batchId.toString());
                            statement.setInt(2, row.sheetRow());
                            statement.setString(3, toJson(row.values()));
                            statement.setString(4, resolved == null ? null : toJson(resolved));
                            statement.setString(5, resolved == null
                                    ? toJson(errors.getOrDefault(row.sheetRow(), List.of())) : null);
                            statement.setString(6, resolved == null ? "ERROR" : "READY");
                        }
                        @Override
                        public int getBatchSize() { return rows.size(); }
                    });
        }
    }

    private String toJson(Object value) {
        return json.writeValueAsString(value);
    }

    private JsonNode jsonOrNull(String value) {
        return value == null ? null : json.readTree(value);
    }

    private Object[] append(Object[] arguments, int size, int offset) {
        Object[] result = java.util.Arrays.copyOf(arguments, arguments.length + 2);
        result[arguments.length] = size;
        result[arguments.length + 1] = offset;
        return result;
    }

    private String sha256(byte[] content) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException("SHA-256 unavailable", failure); }
    }
}
