package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetDailyPublicationPort;
import com.fams.asset.AssetInitialPublicationPort;
import com.fams.job.DurableJobService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ImportRollbackGuardTest {
    private final UUID batch = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetImportExecutionRepository execution = mock(AssetImportExecutionRepository.class);
    private final AssetInitialPublicationPort initial = mock(AssetInitialPublicationPort.class);
    private final AssetDailyPublicationPort daily = mock(AssetDailyPublicationPort.class);
    private final AssetImportRollbackService service = new AssetImportRollbackService(db, execution,
            initial, daily, null, new ObjectMapper(), Clock.systemUTC());
    private final DurableJobService.Claim claim = new DurableJobService.Claim(id, "ASSET_IMPORT_ROLLBACK",
            batch.toString(), 1, "worker", 1, 1, Instant.MAX);

    @Test
    void rollbackRequiresPublishedBatchAndCorrectJobKind() {
        var other = new DurableJobService.Claim(id, "OTHER", batch.toString(), 1, "worker", 1, 1, Instant.MAX);
        assertThatThrownBy(() -> service.rollback(other)).hasMessage("ASSET_IMPORT_ROLLBACK_JOB_INVALID");
        verifyNoInteractions(execution);
        reject("ASSET_IMPORT_NOT_FOUND");
        when(execution.lockPublishedBatch(batch)).thenReturn(
                new AssetImportExecutionRepository.PublishedBatch("ROLLED_BACK", "hash"));
        reject("ASSET_IMPORT_ROLLBACK_NOT_PUBLISHED");
    }

    @Test
    void rollbackRechecksAssignmentJobAndBothRoles() {
        published();
        String invalid = "ASSET_IMPORT_ROLLBACK_JOB_INVALID";
        reject(invalid);
        queued("CANCELLED", 1, id);
        reject(invalid);
        queued("QUEUED", 1, UUID.randomUUID());
        reject(invalid);
        queued("QUEUED", 3, id);
        reject(invalid);
        queued("QUEUED", 1, id);
        reject("ASSET_IMPORT_AUTH_REVOKED");
        when(execution.lockEnabledRole(1, "WAREHOUSE_OPERATOR")).thenReturn(true);
        reject("ASSET_IMPORT_AUTH_REVOKED");
        when(execution.lockEnabledRole(2, "ASSET_ADMIN")).thenReturn(true);
        reject("ASSET_IMPORT_ROLLBACK_NOT_PUBLISHED");
    }

    @ParameterizedTest
    @CsvSource({"1,ACTIVE,INITIAL_IMPORT", "0,DRAFT,INITIAL_IMPORT", "0,ACTIVE,DAILY_IMPORT"})
    void staleCardStatePreventsAnyCancellation(long version, String stage, String source) {
        ready();
        when(execution.lockPublishedAssets(batch)).thenReturn(List.of(
                new AssetImportExecutionRepository.PublishedAsset(10, version, stage, source, AssetImportMode.INITIAL)));
        reject("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        verifyNoInteractions(initial, daily);
    }

    @Test
    void downstreamEventOrLiveExternalLockStopsTheWholeBatch() {
        ready();
        when(execution.lockPublishedAssets(batch)).thenReturn(List.of(
                new AssetImportExecutionRepository.PublishedAsset(10, 0, "DRAFT", "DAILY_IMPORT", AssetImportMode.DAILY)));
        when(execution.hasDownstreamEvent(List.of(10L), "ASSET_DAILY_IMPORTED")).thenReturn(true, false);
        when(execution.hasExternalLock(List.of(10L), batch)).thenReturn(true);
        reject("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        verify(execution, never()).hasExternalLock(any(), any());
        reject("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        verify(execution).hasExternalLock(List.of(10L), batch);
    }

    private void published() {
        when(execution.lockPublishedBatch(batch)).thenReturn(
                new AssetImportExecutionRepository.PublishedBatch("PUBLISHED", "hash"));
    }

    private void queued(String status, long processor, UUID job) {
        when(execution.lockRollback(batch)).thenReturn(
                new AssetImportExecutionRepository.LockedRollback(status, 1, processor, 2L, "撤回", job.toString()));
    }

    private void ready() {
        published();
        queued("QUEUED", 1, id);
        when(execution.lockEnabledRole(1, "WAREHOUSE_OPERATOR")).thenReturn(true);
        when(execution.lockEnabledRole(2, "ASSET_ADMIN")).thenReturn(true);
    }

    private void reject(String code) {
        assertThatThrownBy(() -> service.rollback(claim)).isInstanceOf(IllegalStateException.class).hasMessage(code);
        verify(initial, never()).cancel(anyLong(), any(), anyLong(), anyString(), any());
        verifyNoInteractions(db, daily);
    }
}
