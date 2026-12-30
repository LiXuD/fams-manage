package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentFormat;
import com.fams.attachment.AttachmentIntake;
import com.fams.attachment.AttachmentRegistry;
import com.fams.attachment.AttachmentStorage;
import com.fams.attachment.AttachmentWriter;
import com.fams.attachment.MalwareScanner;
import com.fams.auth.InventoryIdentityPort;
import com.fams.auth.RequisitionActorContext;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class PhotoReplayGuardTest {
    private final AttachmentWriter writer = mock(AttachmentWriter.class);
    private final AttachmentStorage storage = mock(AttachmentStorage.class);
    private final AttachmentRegistry registry = mock(AttachmentRegistry.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InventoryIdentityPort identities = mock(InventoryIdentityPort.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);
    private final InventoryObservationRepository rows = mock(InventoryObservationRepository.class);
    private final InventoryPhotoService service = new InventoryPhotoService(writer, registry, storage, actors,
            identities, mock(JdbcTemplate.class), tasks, rows, Clock.systemUTC(), new ObjectMapper());
    private final UUID event = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final UUID photo = UUID.randomUUID();
    private final UUID uploaded = UUID.randomUUID();

    @BeforeEach
    void participant() throws IOException {
        var current = mock(RequisitionActorContext.Current.class);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.id()).thenReturn(2L);
        when(identities.bindingId(actor)).thenReturn(3L);
        when(tasks.task(1, true)).thenReturn(task);
        when(tasks.activeParticipant(1, 2)).thenReturn(true);
        when(task.taskStatus()).thenReturn("IN_PROGRESS");
        scope(2, 3L, device, null);
        incoming(AttachmentFormat.PNG, MalwareScanner.Result.CLEAN);
    }

    @Test
    void photoIdCannotBeReusedWithOtherNameOrContent() throws IOException {
        String original = UUID.randomUUID().toString();
        when(rows.photoReceipt(4, photo.toString())).thenReturn(
                new InventoryObservationRepository.PhotoReceipt(original, "different", "a.png"),
                new InventoryObservationRepository.PhotoReceipt(original, "same", "b.png"),
                new InventoryObservationRepository.PhotoReceipt(original, "same", "a.png"));
        reject("INVENTORY_PHOTO_KEY_CONFLICT");
        reject("INVENTORY_PHOTO_KEY_CONFLICT");
        assertThat(upload().objectId()).isEqualTo(original);
        verify(storage).delete(uploaded);
        verifyNoInteractions(registry);
    }

    @Test
    void requireLiveIdentityAndUnsubmittedObservation() {
        scope(2, 3L, device, LocalDateTime.of(2026, 1, 1, 0, 0));
        reject("INVENTORY_PHOTO_EXPIRED");
        scope(9, 3L, device, null);
        reject("INVENTORY_PHOTO_IDENTITY");
        scope(2, 9L, device, null);
        reject("INVENTORY_PHOTO_IDENTITY");
        scope(2, 3L, UUID.randomUUID(), null);
        reject("INVENTORY_PHOTO_IDENTITY");
        scope(2, 3L, device, null);
        when(rows.hasObservation(1, event.toString())).thenReturn(true);
        reject("INVENTORY_EVENT_ALREADY_SUBMITTED");
        when(task.taskStatus()).thenReturn("READY");
        reject("INVENTORY_NOT_COLLECTING");
        when(tasks.activeParticipant(1, 2)).thenReturn(false);
        reject("INVENTORY_PARTICIPATION_REQUIRED");
        verifyNoInteractions(registry);
    }

    @Test
    void cleanImageRequiredBeforeRegistration() throws IOException {
        incoming(AttachmentFormat.JPG, MalwareScanner.Result.UNAVAILABLE);
        reject("INVENTORY_PHOTO_SCAN_UNAVAILABLE");
        incoming(AttachmentFormat.JPG, MalwareScanner.Result.INFECTED);
        reject("INVENTORY_PHOTO_REJECTED");
        incoming(AttachmentFormat.PDF, MalwareScanner.Result.CLEAN);
        reject("INVENTORY_PHOTO_IMAGE_REQUIRED");
        verifyNoInteractions(registry);
    }

    private void scope(long owner, Long binding, UUID uploadedDevice, LocalDateTime discarded) {
        when(rows.uploadScope(1, event.toString(), true)).thenReturn(
                new InventoryObservationRepository.UploadScope(4, owner, binding, uploadedDevice.toString(), discarded));
    }

    private void incoming(AttachmentFormat format, MalwareScanner.Result scan) throws IOException {
        var file = new AttachmentStorage.StoredFile(uploaded, 1, "same");
        var attachment = new AttachmentIntake.QuarantinedAttachment(file, format, scan);
        doAnswer(call -> call.<Function<AttachmentIntake.QuarantinedAttachment, ?>>getArgument(3).apply(attachment))
                .when(writer).write(anyString(), anyString(), any(), any());
    }

    private void reject(String code) {
        assertThatThrownBy(this::upload).isInstanceOf(InventoryFailure.class).hasMessage(code);
    }

    private FindingViews.PhotoReceipt upload() throws IOException {
        try (var source = InputStream.nullInputStream()) {
            return service.upload(actor, 1, event, photo, device, "a.png", "image/png", source);
        }
    }
}
