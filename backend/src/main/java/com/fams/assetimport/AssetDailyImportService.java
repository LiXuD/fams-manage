package com.fams.assetimport;

import com.fams.job.DurableJobService;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Queues the operator's confirmed daily preview under the batch row lock. */
@Service
@Profile("fams-product")
public class AssetDailyImportService {
    /** Identifies the durable job associated with an immutable preview. */
    public record Confirmation(UUID batchId, long previewVersion, UUID jobId) { }

    private final AssetImportExecutionRepository execution;
    private final DurableJobService jobs;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;

    AssetDailyImportService(AssetImportExecutionRepository execution, DurableJobService jobs,
            JdbcTemplate db, ObjectMapper json, Clock clock) {
        this.execution = execution;
        this.jobs = jobs;
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Queues the exact saved preview. A repeat returns the same job even after it has finished.
     *
     * @param operatorId account that owns the daily batch
     * @param batchId import batch id
     * @param version expected preview version
     * @return stable confirmation and durable job id
     */
    @Transactional
    public Confirmation confirm(long operatorId, UUID batchId, long version) {
        var batch = execution.lockOwnedDailyBatch(operatorId, batchId);
        if (batch == null) {
            throw new IllegalStateException("ASSET_IMPORT_NOT_FOUND");
        }
        if (batch.previewVersion() != version) {
            throw new IllegalStateException("ASSET_IMPORT_VERSION_CONFLICT");
        }
        if (batch.jobId() != null) {
            return new Confirmation(batchId, version, UUID.fromString(batch.jobId()));
        }
        if (!"PREVIEWED".equals(batch.batchStatus()) || batch.readyRows() == 0) {
            throw new IllegalStateException("ASSET_IMPORT_NOT_READY");
        }
        var job = jobs.submit("ASSET_IMPORT", batchId.toString(), operatorId,
                batchId.toString(), batch.sourceSha256());
        var now = Timestamp.from(clock.instant());
        db.update("UPDATE fams_asset_import_batch SET batch_status='QUEUED',job_id=?,updated_at=? WHERE id=?",
                job.id().toString(), now, batchId.toString());
        db.update("INSERT INTO fams_asset_import_event (batch_id,actor_account_id,action,detail_json,"
                + "occurred_at) VALUES (?,?,'ASSET_IMPORT_DAILY_CONFIRMED',?,?)", batchId.toString(), operatorId,
                json.writeValueAsString(Map.of("previewVersion", version, "jobId", job.id())), now);
        return new Confirmation(batchId, version, job.id());
    }
}
