package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ImportReviewAccessTest {
    private static final LocalDateTime TIME = LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private final AssetImportIntakeRepository intake = mock(AssetImportIntakeRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetImportReviewService reviews =
            new AssetImportReviewService(db, intake, null, new ObjectMapper(), clock);
    private final AssetImportBatchService reports = new AssetImportBatchService(db, intake, null, new ObjectMapper(), clock);
    private final UUID batch = UUID.randomUUID();

    @Test
    void ownedReviewPreservesNullableDecisionAndJob() {
        assertThatThrownBy(() -> reviews.getOwned(1, batch)).hasMessage("ASSET_IMPORT_REVIEW_NOT_FOUND");
        var job = UUID.randomUUID();
        when(intake.findOwnedReview(1, batch)).thenReturn(
                new AssetImportIntakeRepository.OwnedReview("PENDING", 1, 1, null, null),
                new AssetImportIntakeRepository.OwnedReview("APPROVED", 1, 1, 2L, job.toString()));
        assertThat(reviews.getOwned(1, batch)).isEqualTo(
                new AssetImportReviewService.Review(batch, "PENDING", 1, "1", null, null));
        assertThat(reviews.getOwned(1, batch)).isEqualTo(
                new AssetImportReviewService.Review(batch, "APPROVED", 1, "1", "2", job));
    }

    @Test
    void noPreviewNoReadyRowsAndClosedWindowCannotRequestReview() {
        when(intake.lockReviewRequestBatch(1, batch)).thenReturn(
                new AssetImportIntakeRepository.ReviewRequestBatch("CREATED", 1, 1),
                new AssetImportIntakeRepository.ReviewRequestBatch("PREVIEWED", 1, 0),
                new AssetImportIntakeRepository.ReviewRequestBatch("PREVIEWED", 1, 1));
        rejected("ASSET_IMPORT_NOT_READY");
        rejected("ASSET_IMPORT_NOT_READY");
        rejected("ASSET_IMPORT_WINDOW_CLOSED");
        when(intake.lockAssignedWindow(1)).thenReturn(new AssetImportIntakeRepository.WindowExpiry(1, TIME));
        rejected("ASSET_IMPORT_WINDOW_CLOSED");
        verifyNoInteractions(db);
    }

    @Test
    void pendingReviewIsIdempotentOnlyAtExactPreviewVersion() {
        when(intake.lockReviewRequestBatch(1, batch)).thenReturn(
                new AssetImportIntakeRepository.ReviewRequestBatch("PREVIEWED", 1, 1));
        when(intake.lockAssignedWindow(1)).thenReturn(
                new AssetImportIntakeRepository.WindowExpiry(1, TIME.plusSeconds(1)));
        when(intake.lockReviewState(batch)).thenReturn(new AssetImportIntakeRepository.PendingReview("APPROVED", 1),
                new AssetImportIntakeRepository.PendingReview("PENDING", 2),
                new AssetImportIntakeRepository.PendingReview("PENDING", 1));
        rejected("ASSET_IMPORT_REVIEW_LOCKED");
        rejected("ASSET_IMPORT_REVIEW_LOCKED");
        assertThat(reviews.request(1, batch, 1).status()).isEqualTo("PENDING");
        verifyNoInteractions(db);
    }

    @Test
    void reportStateIsCheckedBeforeOpeningSourceWorkbook() {
        assertThatThrownBy(() -> reports.finalReport(0, batch)).hasMessage("ASSET_IMPORT_REQUEST_INVALID");
        assertThatThrownBy(() -> reports.preflightReport(1, null)).hasMessage("ASSET_IMPORT_REQUEST_INVALID");
        assertThatThrownBy(() -> reports.finalReport(1, batch)).hasMessage("ASSET_IMPORT_NOT_FOUND");
        when(intake.findReportSource(1, batch)).thenReturn(new AssetImportIntakeRepository.ReportSource("CREATED", null));
        assertThatThrownBy(() -> reports.preflightReport(1, batch)).hasMessage("ASSET_IMPORT_LOCKED");
        assertThatThrownBy(() -> reports.finalReport(1, batch)).hasMessage("ASSET_IMPORT_LOCKED");
        verifyNoInteractions(db);
    }

    private void rejected(String code) {
        assertThatThrownBy(() -> reviews.request(1, batch, 1)).isInstanceOf(IllegalStateException.class).hasMessage(code);
    }
}
