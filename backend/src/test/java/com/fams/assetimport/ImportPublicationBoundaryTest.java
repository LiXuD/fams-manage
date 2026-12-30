package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ImportPublicationBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final UUID batch = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetImportExecutionRepository execution = mock(AssetImportExecutionRepository.class);
    private final DurableJobService jobs = mock(DurableJobService.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetImportPublicationService publisher = new AssetImportPublicationService(
            db, execution, null, null, null, null, jobs, json, clock);
    private final AssetImportRollbackService rollback = new AssetImportRollbackService(
            db, execution, null, null, jobs, json, clock);

    @ParameterizedTest
    @CsvSource({",OPEN,1,2", "PENDING,OPEN,1,2", "APPROVED,CLOSED,1,2", "APPROVED,OPEN,0,2",
            "APPROVED,OPEN,1,3", "APPROVED,OPEN,1,2"})
    void approvalAndBothCurrentRolesRequiredAtPublication(String status, String window, long seconds, long owner) {
        if (status != null) {
            var expires = LocalDateTime.ofInstant(NOW.plusSeconds(seconds), ZoneOffset.UTC);
            when(execution.lockPublicationReview(batch)).thenReturn(
                    new AssetImportExecutionRepository.PublicationReview(status, owner, 4L, window, expires));
        }
        assertThatThrownBy(this::approval).isInstanceOf(IllegalStateException.class)
                .hasMessage("ASSET_IMPORT_AUTH_REVOKED");
        verifyNoInteractions(db, jobs);
    }

    @Test
    void revokedReviewerBlocksEvenAnEligibleOperator() {
        var future = LocalDateTime.ofInstant(NOW.plusSeconds(1), ZoneOffset.UTC);
        when(execution.lockPublicationReview(batch)).thenReturn(
                new AssetImportExecutionRepository.PublicationReview("APPROVED", 2, 4L, "OPEN", future));
        when(execution.lockEnabledRole(2, "WAREHOUSE_OPERATOR")).thenReturn(true);
        assertThatThrownBy(this::approval).hasMessage("ASSET_IMPORT_AUTH_REVOKED");
        when(execution.lockEnabledRole(4, "ASSET_ADMIN")).thenReturn(true);
        assertThat(approval()).isEqualTo(4L);
    }

    private Long approval() {
        return ReflectionTestUtils.invokeMethod(publisher, "requireInitialApproval", batch, 2L);
    }

    @Test
    void previewCannotChangeCountDailyPayloadOrInitialSheetOrder() {
        var saved = mock(AssetImportExecutionRepository.PublicationBatch.class);
        when(saved.readyRows()).thenReturn(1);
        stale(saved);
        when(saved.readyRows()).thenReturn(0);
        when(saved.importMode()).thenReturn(AssetImportMode.DAILY);
        when(execution.dailyReadyRows(batch)).thenReturn(List.of("{}"));
        stale(saved);
        when(saved.importMode()).thenReturn(AssetImportMode.INITIAL);
        when(db.queryForList(contains("SELECT sheet_row"), eq(Integer.class), eq(batch.toString())))
                .thenReturn(List.of(2));
        stale(saved);
    }

    private void stale(AssetImportExecutionRepository.PublicationBatch saved) {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(publisher, "verifySavedPreview",
                batch, saved, List.of())).isInstanceOf(IllegalStateException.class).hasMessage("ASSET_IMPORT_STALE_PREVIEW");
    }

    static List<RuntimeException> failures() {
        return List.of(new IllegalStateException(), new IllegalStateException("other"),
                new IllegalArgumentException("wrong input"), new IllegalStateException("ASSET_IMPORT_AUTH_REVOKED"),
                new TransientDataAccessResourceException("temporary"));
    }

    @ParameterizedTest
    @MethodSource("failures")
    void publicationAndRollbackRetryOnlyTransientFailures(RuntimeException failure) {
        var publish = claim();
        var undo = claim();
        boolean temporary = failure instanceof TransientDataAccessResourceException;
        boolean revoked = "ASSET_IMPORT_AUTH_REVOKED".equals(failure.getMessage());
        publisher.recordFailure(publish, failure);
        rollback.recordFailure(undo, failure);
        verify(jobs).fail(publish, revoked ? failure.getMessage() : "ASSET_IMPORT_PUBLICATION_FAILED", temporary);
        verify(jobs).fail(undo, revoked ? failure.getMessage() : "ASSET_IMPORT_ROLLBACK_FAILED", temporary);
        if (temporary) {
            verifyNoInteractions(db);
        } else {
            verify(db).update(contains("UPDATE fams_asset_import_batch"), any(), eq(batch.toString()));
            verify(db).update(contains("UPDATE fams_asset_import_rollback"), eq(batch.toString()));
            verify(db).update(contains("INSERT INTO fams_asset_import_event"), eq(batch.toString()),
                    eq(2L), anyString(), any());
        }
    }

    private DurableJobService.Claim claim() {
        var claim = mock(DurableJobService.Claim.class);
        when(claim.businessReference()).thenReturn(batch.toString());
        when(claim.actorId()).thenReturn(2L);
        return claim;
    }
}
