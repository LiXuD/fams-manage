package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReadPort;
import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.InventoryIdentityPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ObservationReceiptBoundaryTest {
    private static final Instant TIME = Instant.parse("2026-01-01T00:00:00Z");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryObservationRepository observations = mock(InventoryObservationRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InventoryIdentityPort identities = mock(InventoryIdentityPort.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final UUID event = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final UUID calibration = UUID.randomUUID();
    private final InventoryObservationService service = new InventoryObservationService(db, tasks, observations,
            new ObjectMapper(), actors, identities, null, Clock.fixed(TIME, ZoneOffset.UTC), null,
            new StaticListableBeanFactory().getBeanProvider(AttachmentEvidencePort.class));

    @BeforeEach
    void participant() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "user", 2, 3, Set.of(Role.EMPLOYEE)));
        when(actor.requestId()).thenReturn(event);
        when(identities.bindingId(actor)).thenReturn(4L);
        when(tasks.task(5, true)).thenReturn(task);
        when(task.id()).thenReturn(5L);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        when(tasks.participant(5, 1)).thenReturn(new InventoryTaskRepository.Participant(null));
        when(tasks.activeParticipant(5, 1)).thenReturn(true);
        when(observations.observationId(5, event.toString())).thenReturn(7L);
    }

    private InventoryObservationInput.Observation input(Long item, String description, UUID anchor) {
        var facts = new InventoryObservationInput.Facts(3L, null, "STORAGE", null, null, "GOOD", null, description);
        return new InventoryObservationInput.Observation(event, item, 0, 0, 2L, device, "CODE", "A", "手工登记",
                facts, null, TIME, TIME, TIME.plusSeconds(259200), anchor, false,
                item == null ? List.of(UUID.randomUUID()) : List.of());
    }

    private void calibrate(long owner, long binding, Instant at) {
        var time = LocalDateTime.ofInstant(at, ZoneOffset.UTC);
        when(observations.calibration(calibration.toString())).thenReturn(
                new InventoryObservationRepository.Calibration(time, time, owner, binding, device.toString()));
    }

    @ParameterizedTest
    @CsvSource({"2,4", "1,3"})
    void receiptAndCalibrationCannotCrossAccountOrBinding(long owner, long binding) {
        var input = input(6L, null, calibration);
        calibrate(owner, binding, TIME);
        when(observations.receipt(5, event.toString())).thenReturn(
                new InventoryObservationRepository.Receipt(owner, binding, "digest", "{}")).thenReturn(null);
        assertThatThrownBy(() -> service.submit(actor, 5, input)).hasMessage("INVENTORY_EVENT_CONFLICT");
        assertThatThrownBy(() -> service.submit(actor, 5, input)).hasMessage("INVENTORY_CALIBRATION_IDENTITY");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"1,2", "0,3"})
    void changedRoundOrAssetCannotCount(long generation, long assetVersion) {
        calibrate(1, 4, TIME);
        when(tasks.lockedItem(5, 6)).thenReturn(new InventoryTaskRepository.Item(
                6, 5, 8, assetVersion, "{}", 1L, 0, 0, generation));
        var result = service.submit(actor, 5, input(6L, null, calibration));
        assertThat(result.outcome()).isEqualTo("OLD_ASSIGNMENT_REVIEW");
        assertThat(result.counted()).isFalse();
    }

    @Test
    void missingCalibrationRoutesToTimeReview() {
        var result = service.submit(actor, 5, input(6L, null, null));
        assertThat(result.outcome()).isEqualTo("TIME_REVIEW");
        assertThat(result.counted()).isFalse();
    }

    @Test
    void unassignedAndNotStartedTasksRejectBeforeWrite() {
        var input = input(6L, null, null);
        when(task.taskStatus()).thenReturn("READY");
        assertThatThrownBy(() -> service.submit(actor, 5, input)).hasMessage("INVENTORY_NOT_COLLECTING");
        when(tasks.participant(5, 1)).thenReturn(null);
        assertThatThrownBy(() -> service.submit(actor, 5, input)).hasMessage("INVENTORY_PARTICIPATION_REQUIRED");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @ValueSource(strings = "  ")
    void findingNeedsDescriptionEvenWithPhoto(String description) {
        var input = input(null, description, null);
        assertThatThrownBy(() -> service.submit(actor, 5, input)).hasMessage("INVENTORY_FINDING_DESCRIPTION_REQUIRED");
        verifyNoInteractions(db);
    }

    @Test
    void completedTaskScanIsReadOnlyEvenForAssignedItem() {
        var assets = mock(AssetInventoryReadPort.class);
        var reader = new InventoryObservationService(db, tasks, observations, new ObjectMapper(), actors,
                identities, assets, Clock.systemUTC(), null, null);
        String token = "a".repeat(43);
        when(task.taskStatus()).thenReturn("COMPLETED");
        when(assets.identify("SCAN", token)).thenReturn(List.of(
                new AssetInventoryReadPort.Identification("8", "A", "设备", 1L, TIME)));
        when(tasks.itemForAsset(5, "8")).thenReturn(new InventoryTaskRepository.Item(6, 5, 8, 2, "{}", 1L, 0, 0, 0));
        assertThat(reader.identifyAndRecord(actor, 5, "SCAN", token).itemId()).isEqualTo("6");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"false,true", "true,false", "true,true"})
    void expiredEvidenceOnlyDiscardsWhenBothProviderAndScopeExist(boolean available, boolean scoped) {
        var beans = new StaticListableBeanFactory();
        var evidence = mock(AttachmentEvidencePort.class);
        if (available) {
            beans.addBean("evidence", evidence);
        }
        var reader = new InventoryObservationService(db, tasks, observations, new ObjectMapper(), actors,
                identities, null, Clock.fixed(TIME.plusSeconds(259200), ZoneOffset.UTC), null,
                beans.getBeanProvider(AttachmentEvidencePort.class));
        if (scoped) {
            var scope = new InventoryObservationRepository.UploadScope(9, 1, 4L, device.toString(), null);
            when(observations.uploadScope(5, event.toString(), false)).thenReturn(scope);
        }
        calibrate(1, 4, TIME);
        var receipt = reader.submit(actor, 5, input(6L, null, calibration));
        assertThat(receipt.outcome()).isEqualTo("EXPIRED");
        verify(evidence, times(available && scoped ? 1 : 0)).discard("INVENTORY_EVENT", 9, "EVENT_EXPIRED");
    }
}
