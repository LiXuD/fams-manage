package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.sql.ResultSet;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ObservationAttachmentGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryObservationRepository observations = mock(InventoryObservationRepository.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final UUID event = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final UUID photo = UUID.randomUUID();

    @Test
    void photoEvidenceIsPinnedToActorDeviceBindingAndCleanObject() {
        var beans = new StaticListableBeanFactory();
        var service = new InventoryObservationService(db, null, observations, new ObjectMapper(), null, null,
                null, Clock.systemUTC(), null, beans.getBeanProvider(AttachmentEvidencePort.class));
        var input = mock(InventoryObservationInput.Observation.class);
        when(input.eventId()).thenReturn(event);
        when(input.deviceId()).thenReturn(device);
        when(input.photoIds()).thenReturn(List.of(photo));
        when(current.id()).thenReturn(2L);
        Runnable check = () -> ReflectionTestUtils.invokeMethod(service, "verifyPhotoScope", 1L, input, true, current, 3L);
        denied(check);
        scope(4, 3, device);
        denied(check);
        scope(2, 4, device);
        denied(check);
        scope(2, 3, UUID.randomUUID());
        denied(check);
        scope(2, 3, device);
        denied(check);
        var evidence = mock(AttachmentEvidencePort.class);
        beans.addBean("port", evidence);
        denied(check);
        when(evidence.clean("INVENTORY_EVENT", 5, 2, photo)).thenReturn(true);
        assertThatCode(check::run).doesNotThrowAnyException();
    }

    private void scope(long actor, long binding, UUID uploadDevice) {
        when(observations.uploadScope(1, event.toString(), false)).thenReturn(
                new InventoryObservationRepository.UploadScope(5, actor, binding, uploadDevice.toString(), null));
    }

    private void denied(Runnable check) {
        assertThatThrownBy(check::run).isInstanceOf(InventoryFailure.class).hasMessage("INVENTORY_PHOTO_NOT_AUTHORIZED");
    }

    @Test
    void revokedParticipantCannotReadEvenWithAdminRole() throws Exception {
        var access = new InventoryAttachmentPort(db);
        Runnable read = () -> access.requireReaderLocked(2, Set.of(Role.EMPLOYEE), 5);
        assertThatThrownBy(read::run).hasMessage("INVENTORY_PHOTO_NOT_FOUND");
        var scope = mock(ResultSet.class);
        when(scope.getLong("task_id")).thenReturn(1L);
        when(scope.getLong("actor_account_id")).thenReturn(7L);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(scope, 0)))
                .when(db).query(contains("FROM fams_inventory_upload_scope"), ArgumentMatchers.<RowMapper<?>>any(), eq(5L));
        assertThatThrownBy(read::run).hasMessage("INVENTORY_PHOTO_NOT_FOUND");
        when(db.queryForList(contains("FROM fams_inventory_observation"), eq(Long.class), eq(5L))).thenReturn(List.of(1L));
        denied(read);
        when(db.queryForList(contains("FROM fams_inventory_participant"), eq(Boolean.class), eq(1L), eq(2L)))
                .thenReturn(List.of(false)).thenReturn(List.of(true));
        denied(read);
        assertThatThrownBy(() -> access.requireReaderLocked(2, Set.of(Role.ASSET_ADMIN), 5))
                .hasMessage("INVENTORY_PARTICIPATION_REVOKED");
    }

    @Test
    void invalidLookupsCannotWriteScanRecognition() {
        var tasks = mock(InventoryTaskRepository.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var identities = mock(RequisitionActorContext.class);
        when(identities.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var service = new InventoryObservationService(db, tasks, observations, new ObjectMapper(),
                identities, null, null, Clock.systemUTC(), null, null);
        assertThatThrownBy(() -> service.identifyAndRecord(actor, 1, "OTHER", "X")).hasMessage("INVENTORY_LOOKUP_INVALID");
        assertThatThrownBy(() -> service.identifyAndRecord(actor, 1, "SCAN", " ")).hasMessage("INVENTORY_LOOKUP_INVALID");
        assertThatThrownBy(() -> service.identifyAndRecord(actor, 1, "CODE", "x".repeat(257)))
                .hasMessage("INVENTORY_LOOKUP_INVALID");
        verify(db, never()).update(anyString(), any(Object[].class));
    }
}
