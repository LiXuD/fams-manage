package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class InitialIssueCommandTest {
    private static final String KEY = "initial-evidence-1";
    private final InitialImportIssueRepository issues = mock(InitialImportIssueRepository.class);
    private final InitialImportIssueEvidenceRepository evidence = mock(InitialImportIssueEvidenceRepository.class);
    private final RequisitionActorContext identities = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final InitialImportIssueEvidenceService attachments = new InitialImportIssueEvidenceService(
            evidence, identities, new ObjectMapper(), Clock.systemUTC());
    private final InitialImportIssueService admin = new InitialImportIssueService(
            issues, identities, new ObjectMapper(), Clock.systemUTC());

    @BeforeEach
    void authenticated() {
        when(identities.revalidateLocked(actor)).thenReturn(current);
        when(current.id()).thenReturn(2L);
    }

    @Test
    void authorizationPrecedesInputValidation() {
        var evidenceError = assertThrows(ResponseStatusException.class,
                () -> attachments.append(actor, 0, KEY, null));
        var adminError = assertThrows(ResponseStatusException.class, () -> admin.followUp(actor, 0, 1, null));
        assertThat(evidenceError.getStatusCode().value()).isEqualTo(403);
        assertThat(adminError.getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(issues, evidence);
    }

    @Test
    void invalidCommandsNeverLockIssue() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        invalid(0, KEY, "名称", "补充");
        invalid(1, "short", "名称", "补充");
        invalid(1, KEY, null, "补充");
        invalid(1, KEY, " ", "补充");
        invalid(1, KEY, "字".repeat(513), "补充");
        invalid(1, KEY, "名称", null);
        invalid(1, KEY, "名称", " ");
        invalid(1, KEY, "名称", "字".repeat(2001));
        verifyNoInteractions(evidence);
    }

    @Test
    void replayChecksBothFieldAndTrimmedTextAndNeverAppends() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        var subject = new InitialImportIssueEvidenceRepository.Subject("batch", 2, 2, null);
        when(evidence.lockOwnedSubject(1, 2)).thenReturn(Optional.of(subject));
        var entry = new InitialImportIssueEvidenceRepository.Entry(3, 2, "名称", "说明",
                LocalDateTime.of(2026, 1, 1, 0, 0));
        when(evidence.replay(1, 2, KEY)).thenReturn(Optional.of(entry));
        assertThat(append("名称", " 说明 ").id()).isEqualTo("3");
        assertThat(assertThrows(ResponseStatusException.class, () -> append("编码", "说明")).getReason())
                .isEqualTo("ASSET_IMPORT_EVIDENCE_KEY_CONFLICT");
        assertThat(assertThrows(ResponseStatusException.class, () -> append("名称", "其他")).getReason())
                .isEqualTo("ASSET_IMPORT_EVIDENCE_KEY_CONFLICT");
        verify(evidence, never()).append(any());
    }

    private InitialImportIssueEvidenceService.Entry append(String field, String detail) {
        return attachments.append(actor, 1, KEY, new InitialImportIssueEvidenceService.Command(field, detail));
    }

    private void invalid(long id, String key, String field, String detail) {
        var input = new InitialImportIssueEvidenceService.Command(field, detail);
        var failure = assertThrows(ResponseStatusException.class, () -> attachments.append(actor, id, key, input));
        assertThat(failure.getReason()).isEqualTo("ASSET_IMPORT_EVIDENCE_INVALID");
    }

    @Test
    void requireFollowUpOwnerDateVersionAndReason() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var date = LocalDate.of(2027, 1, 1);
        invalidFollowUp(0, 0, date, "说明");
        invalidFollowUp(1, -1, date, "说明");
        invalidFollowUp(1, 0, null, "说明");
        invalidFollowUp(1, 0, date, null);
        invalidFollowUp(1, 0, date, " ");
        invalidFollowUp(1, 0, date, "字".repeat(1001));
        verifyNoInteractions(issues);
    }

    private void invalidFollowUp(long id, long version, LocalDate date, String reason) {
        var input = new InitialImportIssueService.FollowUpRequest(reason, date);
        var failure = assertThrows(ResponseStatusException.class, () -> admin.followUp(actor, id, version, input));
        assertThat(failure.getReason()).isEqualTo("ASSET_IMPORT_FOLLOW_UP_INVALID");
    }
}
