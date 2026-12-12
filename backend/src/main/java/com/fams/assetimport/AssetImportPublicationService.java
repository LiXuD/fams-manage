package com.fams.assetimport;

import com.fams.asset.AssetDailyPublicationPort;
import com.fams.asset.AssetInitialPublicationPort;
import com.fams.job.DurableJobService;
import com.fams.masterdata.AssetMasterDataPort;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Rechecks current authority and source facts inside the fenced job completion transaction. */
@Service
@Profile("fams-product")
public class AssetImportPublicationService {
    private final JdbcTemplate db;
    private final AssetImportExecutionRepository execution;
    private final AssetImportCatalogRepository catalog;
    private final AssetInitialPublicationPort assets;
    private final AssetDailyPublicationPort dailyAssets;
    private final AssetMasterDataPort masterData;
    private final DurableJobService jobs;
    private final ObjectMapper json;
    private final Clock clock;

    /**
     * Wires the service to its persistence, catalog, publication, master-data, job, JSON and
     * clock collaborators.
     *
     * @param db JDBC template for the batch, review, window and publication tables
     * @param execution fixed batch and authorization reads
     * @param catalog fresh catalog snapshot source for the publication-time preflight recheck
     * @param assets port creating the initial asset records
     * @param dailyAssets port creating pending inbound cards
     * @param masterData source of the current timezone and parameter version for publication
     * @param jobs durable job service used to fail the claim on permanent errors
     * @param json mapper for the stored column mapping and event details
     * @param clock timestamp source for expiry and audit checks
     */
    public AssetImportPublicationService(JdbcTemplate db, AssetImportExecutionRepository execution,
            AssetImportCatalogRepository catalog,
            AssetInitialPublicationPort assets, AssetDailyPublicationPort dailyAssets, AssetMasterDataPort masterData,
            DurableJobService jobs, ObjectMapper json, Clock clock) {
        this.db = db;
        this.execution = execution;
        this.catalog = catalog;
        this.assets = assets;
        this.dailyAssets = dailyAssets;
        this.masterData = masterData;
        this.jobs = jobs;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Publishes one queued batch inside the fenced job-completion transaction. Locks the batch,
     * treats an already PUBLISHED batch as an idempotent no-op, then rechecks the owner's current
     * role. Initial batches also require a valid administrator approval and open window. Daily
     * batches compare the complete resolved preview and create pending inbound drafts. Cards,
     * per-row results and the final batch audit event commit together.
     *
     * @param claim durable job claim whose business reference is the batch id
     * @throws IllegalArgumentException with code {@code ASSET_IMPORT_JOB_INVALID} when the claim
     *         is not an ASSET_IMPORT job
     * @throws IllegalStateException with code {@code ASSET_IMPORT_JOB_INVALID} when the batch is
     *         missing, fenced to another job or not in QUEUED state,
     *         {@code ASSET_IMPORT_AUTH_REVOKED} when the review, window or current roles no
     *         longer authorize publication, or {@code ASSET_IMPORT_STALE_PREVIEW} when the fresh
     *         preflight disagrees with the persisted ready rows
     */
    public void publish(DurableJobService.Claim claim) {
        if (!"ASSET_IMPORT".equals(claim.kind())) {
            throw new IllegalArgumentException("ASSET_IMPORT_JOB_INVALID");
        }
        UUID batchId = UUID.fromString(claim.businessReference());
        var batch = execution.lockPublicationBatch(batchId);
        if (batch == null || !claim.id().toString().equals(batch.jobId())) {
            throw new IllegalStateException("ASSET_IMPORT_JOB_INVALID");
        }
        if ("PUBLISHED".equals(batch.batchStatus())) { return; }
        if (!"QUEUED".equals(batch.batchStatus())) {
            throw new IllegalStateException("ASSET_IMPORT_JOB_INVALID");
        }
        boolean daily = batch.importMode() == AssetImportMode.DAILY;
        long administratorId = 0;
        if (daily) {
            if (batch.actorAccountId() != claim.actorId()) {
                throw new IllegalStateException("ASSET_IMPORT_AUTH_REVOKED");
            }
            requireCurrentRole(claim.actorId(), "WAREHOUSE_OPERATOR");
        } else {
            administratorId = requireInitialApproval(batchId, claim.actorId());
        }
        var source = AssetImportWorkbook.parse(batch.sourceXlsx());
        Map<String, String> mapping = json.readValue(batch.mappingJson(), new TypeReference<Map<String, String>>() { });
        Map<String, String> selected = AssetImportPreflight.columns(source, mapping);
        Set<String> codes = identifiers(source, selected.get("assetCode"));
        Set<String> serials = identifiers(source, selected.get("serialNumber"));
        var now = clock.instant();
        var checked = AssetImportPreflight.check(source, mapping, catalog.snapshot(codes, serials),
                now, batch.importMode());
        verifySavedPreview(batchId, batch, checked.ready());
        String username = db.queryForObject("SELECT username FROM fams_system_account WHERE id=?",
                String.class, claim.actorId());
        var timezone = masterData.currentZone();
        LocalDate businessDate = LocalDate.ofInstant(now, timezone);
        long parameterId = masterData.currentParameterVersionId();
        var rows = daily ? checked.ready().stream()
                .sorted(java.util.Comparator.comparing(row -> row.assetCode().isEmpty())).toList() : checked.ready();
        for (var row : rows) {
            long id;
            String code;
            if (daily) {
                var created = dailyAssets.create(new AssetDailyPublicationPort.Row(row.assetCode(), row.name(),
                        row.categoryId(), row.organizationId(), row.model(), row.unit(), row.serialNumber(),
                        row.warehouseId(), row.locationId()), new AssetDailyPublicationPort.Context(batchId,
                        row.sheetRow(), claim.actorId(), username, parameterId, businessDate, now));
                id = created.id();
                code = created.code();
            } else {
                var created = createInitial(row, new AssetInitialPublicationPort.Context(batchId, row.sheetRow(),
                        claim.actorId(), username, parameterId, businessDate, now, administratorId, timezone.getId()));
                id = created.id();
                code = created.code();
            }
            db.update("INSERT INTO fams_asset_import_publication (batch_id,sheet_row,asset_id,asset_code,"
                    + "published_at) VALUES (?,?,?,?,?)", batchId.toString(), row.sheetRow(),
                    id, code, Timestamp.from(now));
        }
        db.update("UPDATE fams_asset_import_batch SET batch_status='PUBLISHED',updated_at=? WHERE id=?",
                Timestamp.from(now), batchId.toString());
        db.update("INSERT INTO fams_asset_import_event (batch_id,actor_account_id,action,detail_json,"
                + "occurred_at) VALUES (?,?,'ASSET_IMPORT_PUBLISHED',?,?)", batchId.toString(),
                claim.actorId(), json.writeValueAsString(Map.of("readyRows", checked.ready().size(),
                        "errorRows", checked.errors().stream().map(AssetImportWorkbook.CellError::sheetRow)
                                .collect(Collectors.toSet()).size())), Timestamp.from(now));
    }

    /**
     * Records a publication failure on the job and, for permanent failures, on the batch.
     * Transient data-access failures are marked retryable and leave the batch QUEUED so lease
     * recovery can rerun them; permanent failures extract the {@code ASSET_IMPORT_*} code from
     * the exception when present and move the batch from QUEUED to FAILED with an audit event.
     *
     * @param claim durable job claim that failed
     * @param failure the exception that aborted publication
     */
    @Transactional
    public void recordFailure(DurableJobService.Claim claim, RuntimeException failure) {
        boolean retryable = failure instanceof TransientDataAccessException;
        String code = failure instanceof IllegalStateException state
                && state.getMessage() != null && state.getMessage().startsWith("ASSET_IMPORT_")
                        ? state.getMessage() : "ASSET_IMPORT_PUBLICATION_FAILED";
        jobs.fail(claim, code, retryable);
        if (!retryable) {
            UUID batchId = UUID.fromString(claim.businessReference());
            var now = Timestamp.from(clock.instant());
            db.update("UPDATE fams_asset_import_batch SET batch_status='FAILED',updated_at=? "
                    + "WHERE id=? AND batch_status='QUEUED'", now, batchId.toString());
            db.update("INSERT INTO fams_asset_import_event (batch_id,actor_account_id,action,"
                    + "detail_json,occurred_at) VALUES (?,?,'ASSET_IMPORT_PUBLICATION_FAILED',?,?)",
                    batchId.toString(), claim.actorId(), json.writeValueAsString(Map.of("code", code)), now);
        }
    }

    private AssetInitialPublicationPort.Created createInitial(AssetImportPreflight.ReadyRow row,
            AssetInitialPublicationPort.Context context) {
        var input = new AssetInitialPublicationPort.InitialAsset(row.assetCode(), row.name(),
                row.categoryId(), row.organizationId(), row.model(), row.unit(), row.serialNumber(),
                row.state(), row.warehouseId(), row.locationId(), row.usingOrganizationId(), row.employeeId(),
                row.borrowedDate(), row.expectedReturnDate(), row.preScrapState(), row.scrapReason(),
                row.scrapCondition(), row.proposedDisposition(), row.preRepairState(), row.repairFacts(),
                row.lossFacts(), row.factoryDisposition());
        return assets.create(input, context);
    }

    private long requireInitialApproval(UUID batchId, long actorId) {
        var review = execution.lockPublicationReview(batchId);
        if (review == null || !"APPROVED".equals(review.reviewStatus())
                || !"OPEN".equals(review.windowStatus())
                || !review.expiresAt().toInstant(ZoneOffset.UTC).isAfter(clock.instant())
                || review.processorAccountId() != actorId) {
            throw new IllegalStateException("ASSET_IMPORT_AUTH_REVOKED");
        }
        requireCurrentRole(actorId, "WAREHOUSE_OPERATOR");
        requireCurrentRole(review.decidedBy(), "ASSET_ADMIN");
        return review.decidedBy();
    }

    private void verifySavedPreview(UUID batchId, AssetImportExecutionRepository.PublicationBatch batch,
            List<AssetImportPreflight.ReadyRow> checked) {
        if (checked.size() != batch.readyRows()) {
            throw new IllegalStateException("ASSET_IMPORT_STALE_PREVIEW");
        }
        if (batch.importMode() == AssetImportMode.DAILY) {
            var saved = execution.dailyReadyRows(batchId).stream().map(json::readTree).toList();
            var current = checked.stream().map(row -> json.readTree(json.writeValueAsString(row))).toList();
            if (!saved.equals(current)) {
                throw new IllegalStateException("ASSET_IMPORT_STALE_PREVIEW");
            }
            return;
        }
        var saved = db.queryForList("SELECT sheet_row FROM fams_asset_import_row "
                + "WHERE batch_id=? AND row_status='READY' ORDER BY sheet_row", Integer.class, batchId.toString());
        if (!saved.equals(checked.stream().map(AssetImportPreflight.ReadyRow::sheetRow).toList())) {
            throw new IllegalStateException("ASSET_IMPORT_STALE_PREVIEW");
        }
    }

    private void requireCurrentRole(long accountId, String role) {
        if (!execution.lockEnabledRole(accountId, role)) {
            throw new IllegalStateException("ASSET_IMPORT_AUTH_REVOKED");
        }
    }

    private Set<String> identifiers(AssetImportWorkbook.Parsed parsed, String column) {
        if (column == null) { return Set.of(); }
        Set<String> values = new HashSet<>();
        for (var row : parsed.rows()) {
            String value = row.values().get(column).strip();
            if (!value.isEmpty()) { values.add(value); }
        }
        return values;
    }
}
