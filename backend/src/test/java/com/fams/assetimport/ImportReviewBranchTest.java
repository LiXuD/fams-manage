package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.job.DurableJobService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class ImportReviewBranchTest {
    private static final Instant NOW = Instant.parse("2026-06-01T04:00:00Z");

    @ParameterizedTest
    @CsvSource({"未知,0,2026-06-01T03:59:00Z,2026-06-01T03:58:59Z",
            "'','',2026-06-01T03:59:00Z,''", "在库,1,'',2026-06-01T03:59:00Z"})
    void factoryOpeningDistinguishesMissingInvalidAndReversedFacts(String state, String round,
            String accepted, String dispatch) {
        var fields = Map.of("资产状态", "返厂维修", "维修前状态", state, "当前维修阶段", "已寄出",
                "当前返厂轮次", round, "接修时刻", accepted, "实际寄出时刻", dispatch);
        var sheet = new AssetImportWorkbook.Parsed(List.copyOf(fields.keySet()),
                List.of(new AssetImportWorkbook.DataRow(2, fields)), List.of());
        var catalog = new AssetImportPreflight.Catalog(List.of(), List.of(), List.of(), List.of(),
                List.of(), Set.of(), Set.of());
        var result = AssetImportPreflight.check(sheet, Map.of(), catalog, NOW);
        assertThat(result.ready()).isEmpty();
        var problems = result.errors().stream()
                .filter(e -> Set.of("维修前状态", "当前返厂轮次", "接修时刻", "实际寄出时刻").contains(e.column()))
                .map(e -> e.column() + "/" + e.reason()).toList();
        if (state.isEmpty()) {
            assertThat(problems).containsExactlyInAnyOrder("维修前状态/REQUIRED", "当前返厂轮次/REQUIRED", "实际寄出时刻/REQUIRED");
        } else if (accepted.isEmpty()) {
            assertThat(problems).containsExactly("接修时刻/REQUIRED");
        } else {
            assertThat(problems).containsExactlyInAnyOrder("维修前状态/UNSUPPORTED_PRE_REPAIR_STATE",
                    "当前返厂轮次/INVALID_INITIAL_FACTORY_ROUND", "实际寄出时刻/INITIAL_REPAIR_TIME_ORDER_INVALID");
        }
    }

    @ParameterizedTest
    @CsvSource({"CLOSED,1", "OPEN,0", "OPEN,-1"})
    void closedOrExpiredWindowNeverSubmitsImport(String status, long seconds) {
        var batch = UUID.randomUUID();
        var intake = mock(AssetImportIntakeRepository.class);
        var jobs = mock(DurableJobService.class);
        var service = new AssetImportReviewService(mock(JdbcTemplate.class), intake, jobs,
                new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
        when(intake.lockReviewDecisionBatch(batch)).thenReturn(
                new AssetImportIntakeRepository.ReviewDecisionBatch("PREVIEWED", 2, "hash", 1, 0));
        when(intake.lockReviewWithWindow(batch)).thenReturn(new AssetImportIntakeRepository.DecisionReview(
                "PENDING", 2, 3, status, LocalDateTime.ofInstant(NOW.plusSeconds(seconds), ZoneOffset.UTC)));
        assertThatThrownBy(() -> service.decide(1, batch, true, "复核", 1, 0, true))
                .isInstanceOf(IllegalStateException.class).hasMessage("ASSET_IMPORT_WINDOW_CLOSED");
        verifyNoInteractions(jobs);
    }

    @ParameterizedTest
    @CsvSource({"0,2,0", "1,1,0", "1,2,-1"})
    void invalidPageSourceOrAgeNeverReachesSearch(int page, int row, int age) {
        var issues = mock(InitialImportIssueRepository.class);
        var service = new InitialImportIssueService(issues, null, new ObjectMapper(), Clock.systemUTC());
        var filters = new InitialImportIssueService.Filters(null, row, null, null, null, null, age, false, page);
        var failure = assertThrows(ResponseStatusException.class, () -> service.list(filters, null));
        assertThat(failure.getReason()).isEqualTo("ASSET_IMPORT_ISSUE_FILTER_INVALID");
        verifyNoInteractions(issues);
    }
}
