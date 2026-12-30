package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class BatchStateQueryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final UUID batch = UUID.randomUUID();

    @Test
    void uploadCannotUseAnInvalidModeKeyOrVanishedAccount() {
        var intake = new AssetImportIntakeRepository(db);
        var service = new AssetImportBatchService(db, intake, null, new ObjectMapper(), Clock.systemUTC());
        String key = "1234567890123456";
        assertThatThrownBy(() -> service.upload(1, key, null, null)).hasMessage("ASSET_IMPORT_REQUEST_INVALID");
        assertThatThrownBy(() -> service.upload(1, " " + key, null)).hasMessage("ASSET_IMPORT_REQUEST_INVALID");
        assertThatThrownBy(() -> service.upload(1, key, AssetImportWorkbook.template()))
                .hasMessage("ASSET_IMPORT_REQUEST_INVALID");
    }

    @Test
    void downstreamChecksTreatAnyReturnedRowAsBlocking() {
        var execution = new AssetImportExecutionRepository(db);
        doReturn(List.of(1)).when(db).query(any(PreparedStatementCreator.class),
                ArgumentMatchers.<RowMapper<?>>any());
        assertThat(execution.hasDownstreamEvent(List.of(1L), "ASSET_INITIAL_IMPORTED")).isTrue();
        assertThat(execution.hasExternalLock(List.of(1L), batch)).isTrue();
    }

    @Test
    void pendingReviewRowsKeepResolutionAndErrorsIndependent() throws Exception {
        var review = new AssetImportReviewService(db, null, null, new ObjectMapper(), Clock.systemUTC());
        when(db.queryForObject(contains("FROM fams_asset_import_review"), eq(Integer.class), eq(batch.toString())))
                .thenReturn(null, 0, 1);
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> review.rowsForAdmin(batch, "READY", 1)).hasMessage("ASSET_IMPORT_REVIEW_NOT_FOUND");
        }
        when(db.queryForObject(contains("FROM fams_asset_import_row"), eq(Integer.class), any(Object[].class)))
                .thenReturn(2);
        var row = mock(ResultSet.class);
        when(row.getString("source_json")).thenReturn("{}");
        when(row.getString("resolved_json")).thenReturn(null, "{}");
        when(row.getString("errors_json")).thenReturn("[]", "[]", null);
        doAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(1);
            return List.of(mapper.mapRow(row, 0), mapper.mapRow(row, 1));
        }).when(db).query(contains("FROM fams_asset_import_row"), ArgumentMatchers.<RowMapper<?>>any(), any(Object[].class));
        var result = review.rowsForAdmin(batch, "READY", 1);
        assertThat(result.items().getFirst().resolved()).isNull();
        assertThat(result.items().getFirst().errors().isArray()).isTrue();
        assertThat(result.items().getLast().resolved().isObject()).isTrue();
        assertThat(result.items().getLast().errors()).isNull();
    }
}
