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
import java.util.Optional;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class ImportWindowHistoryTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final LocalDateTime TIME = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetImportIntakeRepository intake = mock(AssetImportIntakeRepository.class);
    private final AssetInitializationWindowService service = new AssetInitializationWindowService(db, intake, clock);

    @Test
    void absentOrExpiredWindowIsNotCurrent() {
        assertThatThrownBy(service::current).hasMessage("ASSET_IMPORT_WINDOW_NOT_FOUND");
        when(intake.findOpenWindow()).thenReturn(new AssetImportIntakeRepository.OpenWindow(1, 2, TIME));
        assertThatThrownBy(service::current).hasMessage("ASSET_IMPORT_WINDOW_NOT_FOUND");
    }

    @Test
    void invalidOrClosedWindowIsNeverWrittenAgain() {
        assertThatThrownBy(() -> service.close(0, 1)).hasMessage("ASSET_IMPORT_WINDOW_INVALID");
        assertThatThrownBy(() -> service.close(1, 0)).hasMessage("ASSET_IMPORT_WINDOW_INVALID");
        assertThatThrownBy(() -> service.close(1, 2)).hasMessage("ASSET_IMPORT_WINDOW_NOT_FOUND");
        when(intake.lockWindow(2)).thenReturn(new AssetImportIntakeRepository.WindowState(3, TIME, "CLOSED"));
        assertThatThrownBy(() -> service.close(1, 2)).hasMessage("ASSET_IMPORT_WINDOW_CLOSED");
        verifyNoInteractions(db);
    }

    @Test
    void evidenceCursorUsesLastVisibleEntryRatherThanLookaheadRow() {
        var evidence = mock(InitialImportIssueEvidenceRepository.class);
        var history = new InitialImportIssueEvidenceService(evidence, null, new ObjectMapper(), clock);
        assertThatThrownBy(() -> history.history(0, 2L, 1)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> history.history(1, 2L, 0)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(evidence);
        when(evidence.findSubject(1, 2L)).thenReturn(Optional.of(
                new InitialImportIssueEvidenceRepository.Subject("batch", 2, 2, null)));
        var rows = LongStream.rangeClosed(1, 21).mapToObj(index ->
                new InitialImportIssueEvidenceRepository.Entry(22 - index, 2, "名称", "补录", TIME)).toList();
        when(evidence.history(1, 22, 21)).thenReturn(rows);
        var page = history.history(1, 2L, 22);
        assertThat(page.items()).hasSize(20);
        assertThat(page.nextBeforeId()).isEqualTo("2");
    }
}
