package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class PreviewOwnershipBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final UUID batch = UUID.randomUUID();
    private final AssetImportIntakeRepository intake = mock(AssetImportIntakeRepository.class);
    private final AssetImportBatchService service = new AssetImportBatchService(db, intake, null,
            new ObjectMapper(), Clock.systemUTC());

    @Test
    void previewRequiresUnpublishedBatchAndNoPendingReview() {
        when(intake.lockPreview(1, batch)).thenReturn(new AssetImportIntakeRepository.PreviewSource(
                null, "PUBLISHED", 1, "INITIAL"), new AssetImportIntakeRepository.PreviewSource(
                null, "PREVIEWED", 1, "INITIAL"));
        reject("ASSET_IMPORT_LOCKED");
        when(intake.findReviewStatus(batch)).thenReturn("PENDING", "REJECTED");
        reject("ASSET_IMPORT_REVIEW_LOCKED");
        reject("ASSET_IMPORT_VERSION_CONFLICT");
        verifyNoInteractions(db);
    }

    private void reject(String code) {
        assertThatThrownBy(() -> service.preview(1, batch, 0, Map.of()))
                .isInstanceOf(IllegalStateException.class).hasMessage(code);
    }

    @Test
    void unownedBatchAndInvalidPaginationCannotReadImportData() {
        invalid("other", 1, 20);
        invalid("READY", Integer.MAX_VALUE, 200);
        invalid("READY", 1, 201);
        verifyNoInteractions(db);
        when(db.queryForObject(contains("FROM fams_asset_import_batch"), eq(Integer.class), any(Object[].class)))
                .thenReturn(null, 0);
        assertThatThrownBy(() -> service.rows(1, batch, null, 1, 10)).hasMessage("ASSET_IMPORT_NOT_FOUND");
        assertThatThrownBy(() -> service.rows(1, batch, "ERROR", 1, 10)).hasMessage("ASSET_IMPORT_NOT_FOUND");
    }

    @Test
    void rowStatusIsBoundToBothCountAndPagedQuery() {
        when(db.queryForObject(contains("FROM fams_asset_import_batch"), eq(Integer.class), any(Object[].class)))
                .thenReturn(1);
        when(db.queryForObject(contains("FROM fams_asset_import_row"), eq(Integer.class), any(Object[].class)))
                .thenReturn(15);
        assertThat(service.rows(1, batch, "ERROR", 2, 10).total()).isEqualTo(15);
        verify(db).queryForObject(contains("AND row_status=?"), eq(Integer.class), eq(batch.toString()), eq("ERROR"));
        verify(db).query(contains("AND row_status=?"), ArgumentMatchers.<RowMapper<?>>any(), eq(batch.toString()),
                eq("ERROR"), eq(10), eq(10));
        assertThat(service.rows(1, batch, null, 1, 10).total()).isEqualTo(15);
        verify(db).query(contains("WHERE batch_id=? ORDER BY"), ArgumentMatchers.<RowMapper<?>>any(),
                eq(batch.toString()), eq(10), eq(0));
    }

    private void invalid(String status, int page, int size) {
        assertThatThrownBy(() -> service.rows(1, batch, status, page, size))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("ASSET_IMPORT_REQUEST_INVALID");
    }
}
