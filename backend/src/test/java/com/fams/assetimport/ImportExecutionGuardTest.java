package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.job.DurableJobService;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ImportExecutionGuardTest {
    private final UUID job = UUID.randomUUID();
    private final UUID batch = UUID.randomUUID();
    private final AssetImportExecutionRepository repository = mock(AssetImportExecutionRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetImportPublicationService publisher = new AssetImportPublicationService(db, repository,
            null, null, null, null, null, new ObjectMapper(), Clock.systemUTC());

    @Test
    void rejectUnrelatedJobsAndInvalidStateBeforeReadingPayload() {
        assertThatThrownBy(() -> publisher.publish(claim("OTHER"))).hasMessage("ASSET_IMPORT_JOB_INVALID");
        verifyNoInteractions(repository);
        var claim = claim("ASSET_IMPORT");
        assertThatThrownBy(() -> publisher.publish(claim)).hasMessage("ASSET_IMPORT_JOB_INVALID");
        stored("QUEUED", UUID.randomUUID(), 1);
        assertThatThrownBy(() -> publisher.publish(claim)).hasMessage("ASSET_IMPORT_JOB_INVALID");
        stored("PREVIEWED", job, 1);
        assertThatThrownBy(() -> publisher.publish(claim)).hasMessage("ASSET_IMPORT_JOB_INVALID");
        stored("PUBLISHED", job, 1);
        assertThatCode(() -> publisher.publish(claim)).doesNotThrowAnyException();
        verifyNoInteractions(db);
    }

    @Test
    void dailyJobRequiresOriginalOperatorAndCurrentWarehouseRole() {
        var claim = claim("ASSET_IMPORT");
        stored("QUEUED", job, 2);
        assertThatThrownBy(() -> publisher.publish(claim)).hasMessage("ASSET_IMPORT_AUTH_REVOKED");
        stored("QUEUED", job, 1);
        assertThatThrownBy(() -> publisher.publish(claim)).hasMessage("ASSET_IMPORT_AUTH_REVOKED");
        verifyNoInteractions(db);
    }

    private DurableJobService.Claim claim(String kind) {
        return new DurableJobService.Claim(job, kind, batch.toString(), 1, "worker", 1, 1, Instant.MAX);
    }

    private void stored(String status, UUID ownerJob, long account) {
        when(repository.lockPublicationBatch(batch)).thenReturn(new AssetImportExecutionRepository.PublicationBatch(
                status, ownerJob.toString(), null, null, 1, account, AssetImportMode.DAILY));
    }
}
