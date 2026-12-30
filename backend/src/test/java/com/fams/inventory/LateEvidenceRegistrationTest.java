package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class LateEvidenceRegistrationTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryLateRegistrationRepository rows = mock(InventoryLateRegistrationRepository.class);
    private final InventorySealSourceRepository originals = mock(InventorySealSourceRepository.class);
    private final InventoryLateEvidencePort service = new InventoryLateEvidencePort(db, rows, originals, new ObjectMapper());
    private final InventoryLateEvidencePort.Task task = new InventoryLateEvidencePort.Task(1, "COMPLETED", 2);

    @Test
    void onlyNewTerminalReviewEvidenceCanBeRegistered() {
        var open = new InventoryLateEvidencePort.Task(1, "IN_PROGRESS", 1);
        assertThatThrownBy(() -> service.append(open, 3)).hasMessage("Terminal inventory task required");
        verifyNoInteractions(rows);
        observation(4L, "EXPIRED");
        service.append(task, 3);
        observation(4L, "ACCEPTED");
        assertThatThrownBy(() -> service.append(task, 3)).hasMessage("Terminal supplemental outcome required");
        observation(4L, "TIME_REVIEW");
        when(rows.alreadyRegistered(3)).thenReturn(true);
        service.append(task, 3);
        verifyNoInteractions(db, originals);
    }

    @ParameterizedTest
    @CsvSource({",LATE_REVIEW,FINDING", ",TIME_REVIEW,TIME_UNVERIFIED", "4,LATE_REVIEW,NO_ACCEPTED"})
    void itemlessOrUnverifiedEvidenceRequiresReview(Long item, String outcome, String kind) {
        observation(item, outcome);
        service.append(task, 3);
        recorded(kind, true);
    }

    @ParameterizedTest
    @CsvSource({",FROZEN_CONFLICT,true", "different,FROZEN_CONFLICT,true", "same,FACTS_MATCH,false"})
    void compareAgainstOnlyTheSealedAcceptance(String hash, String kind, boolean needsReview) {
        observation(4L, "LATE_REVIEW");
        when(rows.seal(1)).thenReturn(new InventoryLateRegistrationRepository.Seal("seal", NOW));
        when(rows.sealedItem(1, 4L)).thenReturn(
                "{\"review\":{\"review_status\":\"ACCEPTED\",\"observation_id\":\"8\"}}");
        when(rows.factHash(1, 8L)).thenReturn(hash);
        service.append(task, 3);
        recorded(kind, needsReview);
        verifyNoInteractions(originals);
    }

    @ParameterizedTest
    @CsvSource({",NO_ACCEPTED", "null,NO_ACCEPTED", "{},NO_ACCEPTED"})
    void incompleteSealNeverFallsBackToLaterAcceptance(String frozen, String expected) {
        observation(4L, "LATE_REVIEW");
        when(rows.seal(1)).thenReturn(new InventoryLateRegistrationRepository.Seal("seal", NOW));
        when(rows.sealedItem(1, 4L)).thenReturn(frozen);
        service.append(task, 3);
        recorded(expected, true);
        verifyNoInteractions(originals);
    }

    private void observation(Long item, String outcome) {
        when(rows.observation(1, 3)).thenReturn(
                new InventoryLateRegistrationRepository.Observation(item, NOW, NOW, NOW, outcome,
                        "{\"actual\":{\"condition\":\"GOOD\"}}", "same"));
    }

    private void recorded(String kind, boolean review) {
        verify(db).update(contains("INSERT INTO fams_inventory_late_case"), eq(3L), eq(1L), eq(kind), eq(review),
                any(), any(), anyString(), anyString(), eq(NOW));
        if (review) {
            verify(db).update(contains("INSERT INTO fams_todo"), eq(3L), eq(NOW));
        } else {
            verify(db, never()).update(contains("INSERT INTO fams_todo"), any(Object[].class));
        }
    }

    @Test
    void matchingDamagedEvidenceStillNeedsReviewOnUnsealedTerminalTask() {
        var terminal = new InventoryLateEvidencePort.Task(1, "TERMINATED", 2);
        when(rows.observation(1, 3)).thenReturn(new InventoryLateRegistrationRepository.Observation(
                4L, NOW, NOW, NOW, "LATE_REVIEW", "{\"actual\":{\"condition\":\"DAMAGED\"}}", "same"));
        when(rows.factHash(1, 8L)).thenReturn("same");
        var review = new InventorySelectionRepository.Review(4, 0, 1, 8L, "ACCEPTED", NOW, 1,
                "核对", "依据", 7, "admin", NOW, 1);
        when(originals.acceptedReview(1, 4)).thenReturn(review);
        service.append(terminal, 3);
        verify(db).update(contains("INSERT INTO fams_inventory_late_case"), eq(3L), eq(1L), eq("FACTS_MATCH"),
                eq(true), any(), eq(8L), anyString(), anyString(), eq(NOW));
        verify(db).update(contains("LATE_EVIDENCE_REVIEW"), eq(3L), eq(NOW));
        verify(db).update(contains("LATE_DAMAGE_REPAIR"), eq(3L), eq(NOW));
    }
}
