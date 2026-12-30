package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInitialPublicationPort;
import com.fams.job.DurableJobService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ReviewAndQueueInvariantTest {
    private final UUID batch = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private final AssetImportIntakeRepository intake = mock(AssetImportIntakeRepository.class);
    private final AssetImportExecutionRepository execution = mock(AssetImportExecutionRepository.class);
    private final DurableJobService jobs = mock(DurableJobService.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetImportRollbackService rollback = new AssetImportRollbackService(db, execution,
            mock(AssetInitialPublicationPort.class), null, jobs, json, clock);
    private final AssetImportReviewService review = new AssetImportReviewService(db, intake, jobs, json, clock);

    @ParameterizedTest
    @CsvSource({",PREVIEWED,2,1", "REJECTED,PREVIEWED,2,1", "PENDING,QUEUED,2,1",
            "PENDING,PREVIEWED,1,1", "PENDING,PREVIEWED,2,9"})
    void adminMustNotApproveOwnOrSupersededPreview(String status, String batchStatus, long processor, long version) {
        when(intake.lockReviewDecisionBatch(batch)).thenReturn(
                new AssetImportIntakeRepository.ReviewDecisionBatch(batchStatus, 1, "hash", 1, 0));
        if (status != null) {
            when(intake.lockReviewWithWindow(batch)).thenReturn(new AssetImportIntakeRepository.DecisionReview(
                    status, version, processor, "OPEN", LocalDateTime.of(2026, 1, 1, 0, 0)));
        }
        assertThatThrownBy(() -> review.decide(1, batch, true, "核对", 1, 0, true))
                .hasMessage("ASSET_IMPORT_REVIEW_LOCKED");
        verifyNoInteractions(jobs, db);
    }

    @Test
    void pendingRollbackReplaysOnlySameTrimmedReason() {
        when(execution.lockOwnedBatchStatus(1, batch)).thenReturn("QUEUED", "PUBLISHED");
        assertThatThrownBy(() -> rollback.request(1, batch, "重复导入")).hasMessage("ASSET_IMPORT_ROLLBACK_NOT_PUBLISHED");
        when(execution.lockPublishedAssets(batch)).thenReturn(List.of(
                new AssetImportExecutionRepository.PublishedAsset(4, 0, "ACTIVE", "INITIAL_IMPORT", AssetImportMode.INITIAL)));
        when(execution.lockRollback(batch)).thenReturn(state("PENDING", 1));
        assertThat(rollback.request(1, batch, " 重复导入 ").version()).isEqualTo(3);
        assertThatThrownBy(() -> rollback.request(1, batch, "其他原因")).hasMessage("ASSET_IMPORT_ROLLBACK_LOCKED");
        when(execution.lockRollback(batch)).thenReturn(state("APPROVED", 1));
        assertThatThrownBy(() -> rollback.request(1, batch, "重复导入")).hasMessage("ASSET_IMPORT_ROLLBACK_LOCKED");
        verifyNoInteractions(jobs, db);
    }

    @Test
    void onlyIndependentApproverAndDesignatedOperatorCanAdvanceRollback() {
        when(execution.lockPublishedBatch(batch)).thenReturn(
                new AssetImportExecutionRepository.PublishedBatch("PUBLISHED", "hash"));
        when(execution.lockRollback(batch)).thenReturn(null, state("QUEUED", 1), state("PENDING", 1),
                null, state("PENDING", 1), state("APPROVED", 2));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> rollback.decide(1, batch, true, "已核对")).hasMessage("ASSET_IMPORT_ROLLBACK_LOCKED");
        }
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> rollback.queue(1, batch)).hasMessage("ASSET_IMPORT_ROLLBACK_LOCKED");
        }
        verifyNoInteractions(jobs, db);
    }

    @Test
    void rollbackReadPreservesAbsentAndPresentJobIds() {
        var jobId = UUID.randomUUID();
        when(execution.findOwnedRollback(1, batch)).thenReturn(null,
                new AssetImportExecutionRepository.RollbackState("PENDING", 1, null),
                new AssetImportExecutionRepository.RollbackState("QUEUED", 2, jobId.toString()));
        assertThatThrownBy(() -> rollback.getOwned(1, batch)).hasMessage("ASSET_IMPORT_ROLLBACK_NOT_FOUND");
        assertThat(rollback.getOwned(1, batch).jobId()).isNull();
        assertThat(rollback.getOwned(1, batch).jobId()).isEqualTo(jobId);
    }

    @Test
    void missingDraftOrZeroReadyRowsCannotQueueDailyJob() {
        var daily = new AssetDailyImportService(execution, jobs, db, json, clock);
        when(execution.lockOwnedDailyBatch(1, batch)).thenReturn(null,
                new AssetImportExecutionRepository.DailyBatch("UPLOADED", 1, 3, "hash", null),
                new AssetImportExecutionRepository.DailyBatch("PREVIEWED", 1, 0, "hash", null));
        assertThatThrownBy(() -> daily.confirm(1, batch, 1)).hasMessage("ASSET_IMPORT_NOT_FOUND");
        assertThatThrownBy(() -> daily.confirm(1, batch, 1)).hasMessage("ASSET_IMPORT_NOT_READY");
        assertThatThrownBy(() -> daily.confirm(1, batch, 1)).hasMessage("ASSET_IMPORT_NOT_READY");
        verifyNoInteractions(jobs, db);
    }

    private AssetImportExecutionRepository.LockedRollback state(String status, long processor) {
        return new AssetImportExecutionRepository.LockedRollback(status, 3, processor, null, "重复导入", null);
    }
}
