package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

class IssueHistoryBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-01-02T00:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final ObjectMapper json = new ObjectMapper();
    private final InitialImportIssueRepository rows = mock(InitialImportIssueRepository.class);
    private final RequisitionActorContext identities = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InitialImportIssueService service = new InitialImportIssueService(rows, identities, json, clock);

    @Test
    void absentCalendarAndEmptyWeekUseHistoricalDefaults() {
        for (String stored : List.of("null", "{}", "{\"workWeek\":[]}")) {
            var calendar = InitialImportCalendar.read(json, stored);
            assertThat(calendar.zone().getId()).isEqualTo("Asia/Shanghai");
            assertThat(calendar.snapshot().path("workWeek").size()).isEqualTo(5);
        }
    }

    @Test
    void previousIssueWithoutDeadlineOrErrorsIsNotOverdueAndAgeIsNeverNegative() {
        var batch = UUID.randomUUID();
        var first = LocalDateTime.ofInstant(NOW.plusSeconds(1), ZoneOffset.UTC);
        var issue = new InitialImportIssueRepository.Row(1, batch.toString(), 2, 3, "operator", first,
                null, null, 0, null, null, null);
        when(rows.find(any())).thenReturn(List.of(issue));
        var input = new InitialImportIssueService.Filters(batch, 2, null, null, NOW.minusSeconds(60), null,
                null, false, 1);
        var result = service.list(input, 3L).items().getFirst();
        assertThat(result.ageDays()).isZero();
        assertThat(result.batchId()).isEqualTo(batch);
        assertThat(result.problems()).isEmpty();
        assertThat(result.overdue()).isFalse();
    }

    @Test
    void nextDateCannotBeTodayOrExceedDatabaseYear() {
        when(identities.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(
                3, "admin", 4, 5, Set.of(Role.ASSET_ADMIN)));
        when(rows.lockOpenIssue(1)).thenReturn(Optional.of("{\"timezone\":\"UTC\"}"));
        for (var date : List.of(LocalDate.ofInstant(NOW, ZoneOffset.UTC), LocalDate.of(10000, 1, 1))) {
            var command = new InitialImportIssueService.FollowUpRequest("再次跟进", date);
            assertThatThrownBy(() -> service.followUp(actor, 1, 0, command))
                    .hasMessageContaining("ASSET_IMPORT_FOLLOW_UP_DATE_INVALID");
        }
        verify(rows, never()).addFollowUp(any());
    }

    @Test
    void resolvedOrUnmatchedProblemsRejectNewEvidence() {
        var evidence = mock(InitialImportIssueEvidenceRepository.class);
        var history = new InitialImportIssueEvidenceService(evidence, identities, json, clock);
        when(identities.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(
                3, "operator", 4, 5, Set.of(Role.WAREHOUSE_OPERATOR)));
        var command = new InitialImportIssueEvidenceService.Command("名称", "已补充");
        var closed = new InitialImportIssueEvidenceRepository.Subject("batch", 2, 3, LocalDateTime.MIN);
        var open = new InitialImportIssueEvidenceRepository.Subject("batch", 2, 3, null);
        when(evidence.lockOwnedSubject(1, 3)).thenReturn(Optional.of(closed)).thenReturn(Optional.of(open));
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> history.append(actor, 1, "1234567890123456", command))
                    .hasMessageContaining("ASSET_IMPORT_EVIDENCE_SUBJECT_CHANGED");
        }
        verify(evidence, never()).append(any());
    }

    @Test
    void missingMappingAndOwnerScopedHistoryPreserveRequestIdentity() {
        var batches = mock(AssetImportBatchService.class);
        var actors = mock(AssetActorContext.class);
        when(actors.requireWarehouseOperator()).thenReturn(new AssetActorContext.Actor(3, "operator", true, false, "W", "id"));
        var imports = new AssetImportController(batches, actors);
        UUID batch = UUID.randomUUID();
        imports.preview(batch, 0, null);
        imports.preview(batch, 1, new AssetImportController.MappingRequest(null));
        verify(batches).preview(3, batch, 0, Map.of());
        verify(batches).preview(3, batch, 1, Map.of());
        var evidence = mock(InitialImportIssueEvidenceService.class);
        var controller = new InitialImportIssueController(service, actors, identities, evidence);
        controller.evidenceHistory(1, true, 4L);
        verify(evidence).history(1, 3L, 4);
        var request = new MockHttpServletRequest();
        assertThat(controller.invalid(request).getBody().getRequestId()).isNotNull();
        request.setAttribute("fams.request.id", batch);
        assertThat(controller.invalid(request).getBody().getRequestId()).isEqualTo(batch);
    }
}
