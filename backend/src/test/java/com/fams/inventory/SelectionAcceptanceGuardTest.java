package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReviewPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.inventory.InventorySelectionRepository.Event;
import com.fams.inventory.InventorySelectionRepository.Observation;
import com.fams.inventory.InventorySelectionRepository.Review;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class SelectionAcceptanceGuardTest {
    private static final LocalDateTime START = LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final InventorySelectionRepository selections = mock(InventorySelectionRepository.class);
    private final InventoryDifferenceService differences = mock(InventoryDifferenceService.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final AssetInventoryReviewPort assets = mock(AssetInventoryReviewPort.class);
    private final UUID key = UUID.randomUUID();
    private final InventorySelectionService service = new InventorySelectionService(mock(JdbcTemplate.class),
            tasks, selections, new ObjectMapper(), actors, assets, Clock.systemUTC(), differences);
    private String digest;

    @BeforeEach
    void selectedItem() {
        when(actor.requestId()).thenReturn(key);
        when(actors.revalidateLocked(actor))
                .thenReturn(new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN)));
        when(tasks.findTask(1, true)).thenReturn(task);
        when(task.id()).thenReturn(1L);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(task.publishedAt()).thenReturn(START);
        when(tasks.lockedItem(1, 2)).thenReturn(new InventoryTaskRepository.Item(2, 1, 3, 1, "{}", 7L, 0, 1, 0));
        when(assets.matchesVersion(3, 1)).thenReturn(true);
        var context = new AssetInventoryReviewPort.Context("{\"locationId\":9}", List.of());
        when(assets.contexts(List.of(3L), Instant.EPOCH)).thenReturn(Map.of(3L, context));
        review("SELECTED");
        digest = service.detail(actor, 1, 2, 1, 10).contextDigest();
    }

    @Test
    void selectionEventMustMatchStatusAndMovementDigest() {
        reject("INVENTORY_REVIEW_SELECTION_REQUIRED");
        event("REJECTED", digest);
        reject("INVENTORY_REVIEW_SELECTION_REQUIRED");
        event("SELECTED", "old");
        reject("INVENTORY_REVIEW_CONTEXT_CHANGED");
        verify(selections, never()).observations(1, 2, 0);
    }

    @Test
    void staleTaskAndStaleReviewCannotReachEvidenceAcceptance() {
        when(task.version()).thenReturn(1L);
        reject("INVENTORY_REVIEW_TASK_CHANGED");
        when(task.version()).thenReturn(0L);
        when(task.taskStatus()).thenReturn("ENDED");
        reject("INVENTORY_REVIEW_TASK_CHANGED");
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        review("ACCEPTED");
        reject("INVENTORY_REVIEW_VERSION_CONFLICT");
        review("REJECTED");
        reject("INVENTORY_REVIEW_VERSION_CONFLICT");
        when(selections.review(2, 0)).thenReturn(null);
        reject("INVENTORY_REVIEW_VERSION_CONFLICT");
    }

    @Test
    void counterEvidenceRequiresDispositionAndAllDimensions() {
        event("SELECTED", digest);
        var ignored = observation(5, "DUPLICATE");
        var disputed = observation(6, "CONFLICT_REVIEW");
        when(selections.observations(1, 2, 0)).thenReturn(List.of(ignored, disputed));
        reject("INVENTORY_REVIEW_UNDECIDED_EVIDENCE");
        verify(selections, never()).hasCounterDisposition(5, 4L, 1);
        when(selections.hasCounterDisposition(6, 4L, 1)).thenReturn(true);
        when(differences.requiredDimensions(eq(1L), eq(Instant.EPOCH), any())).thenReturn(Set.of("CONFLICT"));
        reject("INVENTORY_REVIEW_UNRESOLVED_DIMENSIONS");
    }

    @ParameterizedTest
    @CsvSource({"UNKNOWN,SELECTED,ACCEPTED,INVENTORY_REVIEW_METHOD_INVALID",
            "SUPPLEMENTAL,SELECTED,ACCEPTED,INVENTORY_REVIEW_COUNTEREVIDENCE_REQUIRED",
            "VERIFY_SELECTED,ACCEPTED,ACCEPTED,INVENTORY_REVIEW_COUNTEREVIDENCE_REQUIRED",
            "VERIFY_SELECTED,SELECTED,EXPIRED,INVENTORY_SELECTION_EVIDENCE_INELIGIBLE"})
    void decisionMatchesReviewAndObservation(String method, String status, String outcome, String code) {
        review(status);
        var observation = observation(4, outcome);
        when(selections.observation(1, 2, 4, 0)).thenReturn(observation);
        var input = new InventoryEvidenceInput.Decision(4, 0, 1, 1, digest, method, List.of(), "核对记录", "已复核所有现场实物和照片");
        assertThatThrownBy(() -> service.decideEvidence(actor, 1, 2, 0, key, input)).hasMessage(code);
    }

    private void reject(String code) {
        var input = new InventoryEvidenceInput.Acceptance(0, 1, 1, digest, "核对记录", "已复核所有现场实物和照片");
        assertThatThrownBy(() -> service.acceptSelected(actor, 1, 2, 0, key, input)).hasMessage(code);
    }

    private void review(String status) {
        var row = new Review(2, 0, 1, 4L, status, START, 1, "reason", "evidence", 7, "admin", START, 1);
        when(selections.review(2, 0)).thenReturn(row);
    }

    private void event(String status, String context) {
        var row = mock(Event.class);
        when(row.reviewStatus()).thenReturn(status);
        when(row.movementDigest()).thenReturn(context);
        when(selections.event(2, 0, 1)).thenReturn(row);
    }

    private Observation observation(long id, String outcome) {
        return new Observation(id, 2L, 0, START, START.plusDays(3), START, START, "c", START, "{}", outcome, "{}");
    }

    @Test
    void chosenEvidenceMustMatchMovementDigest() {
        review("SELECTED");
        event("SELECTED", "old");
        var input = new InventoryEvidenceInput.Decision(4, 0, 1, 0, "a".repeat(64), "NOTE",
                List.of(), "已核对", "逐项核对现场证据");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "verifyEvidenceLinks",
                tasks.lockedItem(1, 2), selections.review(2, 0), observation(4, "TIME_REVIEW"), input, true))
                .hasMessage("INVENTORY_REVIEW_CONTEXT_CHANGED");
    }

    @Test
    void missingCalibrationAndMismatchedExpiryRequireRecollection() {
        var source = mock(Observation.class);
        when(source.calibratedPersistedAt()).thenReturn(START);
        when(source.firstPersistedAt()).thenReturn(START);
        when(source.clientExpiresAt()).thenReturn(START.plusHours(71));
        when(source.calibrationId()).thenReturn("c");
        when(selections.sharedCalibration("c")).thenReturn(null, new InventorySelectionRepository.Calibration(START, START));
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "retention", source, Instant.EPOCH))
                    .hasMessage("INVENTORY_REVIEW_RECOLLECTION_REQUIRED");
        }
    }
}
