package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.InventoryIdentityPort;
import com.fams.auth.InventorySynchronizationIdentityPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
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

class SyncDeclarationGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventorySynchronizationRepository reads = mock(InventorySynchronizationRepository.class);
    private final InventoryTaskRepository tasks = mock(InventoryTaskRepository.class);
    private final InventoryIdentityPort identities = mock(InventoryIdentityPort.class);
    private final InventorySynchronizationIdentityPort states = mock(InventorySynchronizationIdentityPort.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final UUID device = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();
    private final InventorySynchronizationService service = new InventorySynchronizationService(
            db, reads, tasks, new ObjectMapper(), actors, identities, states, Clock.systemUTC());

    @BeforeEach
    void participant() {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.id()).thenReturn(2L);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(identities.bindingId(actor)).thenReturn(3L);
        when(tasks.activeParticipant(1, 2)).thenReturn(true);
    }

    @Test
    void requireBindingAndCurrentParticipation() {
        when(identities.bindingId(actor)).thenReturn(null);
        reject("INVENTORY_MINI_BINDING_REQUIRED");
        verifyNoInteractions(reads);
        when(identities.bindingId(actor)).thenReturn(3L);
        when(tasks.activeParticipant(1, 2)).thenReturn(false);
        reject("INVENTORY_PARTICIPATION_REQUIRED");
    }

    @ParameterizedTest
    @CsvSource({"CLOSED,4,5,6", "IN_PROGRESS,9,5,6", "IN_PROGRESS,4,9,6", "WAITING_REVIEW,4,5,7"})
    void changedTaskAssignmentOrWatermarkCannotBeDeclared(String status, long version, long assignment, long watermark) {
        when(reads.lockedTask(1)).thenReturn(new InventorySynchronizationRepository.Task(status, version, assignment));
        when(reads.watermark(1, 2, 3L, device.toString())).thenReturn(watermark);
        reject("INVENTORY_SYNC_CONTEXT_CHANGED");
        verifyNoInteractions(states);
    }

    @Test
    void missingDisabledOrReboundIdentityCannotDeclare() {
        when(reads.lockedTask(1)).thenReturn(new InventorySynchronizationRepository.Task("IN_PROGRESS", 4, 5));
        when(reads.watermark(1, 2, 3L, device.toString())).thenReturn(6L);
        reject("INVENTORY_SYNC_IDENTITY_INVALID");
        when(states.states(List.of(2L))).thenReturn(Map.of(2L, state(false, 3L)));
        reject("INVENTORY_SYNC_IDENTITY_INVALID");
        when(states.states(List.of(2L))).thenReturn(Map.of(2L, state(true, 4L)));
        reject("INVENTORY_SYNC_IDENTITY_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"1,3", "2,4", "2,3"})
    void receiptMustMatchOperatorBindingAndPayload(long operator, long binding) {
        when(reads.receipt(1, key)).thenReturn(new InventorySynchronizationRepository.Receipt(
                operator, binding, "different", "{}"));
        reject("INVENTORY_SYNC_REQUEST_CONFLICT");
    }

    @ParameterizedTest
    @CsvSource({"false,3,1,5,0,0,IDENTITY_DISABLED", "true,,1,5,0,0,UNBOUND_OBSERVATION",
            "true,4,1,5,0,0,BINDING_CHANGED", "true,3,2,5,0,0,BINDING_CHANGED",
            "true,3,1,6,0,0,ASSIGNMENT_CHANGED", "true,3,1,5,1,0,NEW_OBSERVATION",
            "true,3,1,5,0,1,LOCAL_EVIDENCE_MISSING", "true,3,1,5,0,0,DECLARED"})
    void deviceReasonExplainsWhyDeclarationIsNoLongerUsable(boolean enabled, Long binding, long bindingVersion,
            long assignment, long watermark, long unresolved, String expected) {
        var task = new InventorySynchronizationRepository.Task("IN_PROGRESS", 4, 5);
        var declaration = new InventorySynchronizationRepository.Declaration(
                1, bindingVersion, assignment, watermark, unresolved, null);
        String reason = ReflectionTestUtils.invokeMethod(service, "deviceReason", 1L, 2L, binding,
                device.toString(), task, state(enabled, 3L), declaration);
        assertThat(reason).isEqualTo(expected);
    }

    private InventorySynchronizationIdentityPort.State state(boolean enabled, Long binding) {
        return new InventorySynchronizationIdentityPort.State("盘点员", enabled, binding, 1L);
    }

    private void reject(String code) {
        var input = new InventorySynchronizationInput.Declaration(device, 5, "6", "[]", 0, true, true);
        assertThatThrownBy(() -> service.declare(actor, 1, 4, key, input))
                .isInstanceOf(InventoryFailure.class).hasMessage(code);
        verifyNoInteractions(db);
    }

    @Test
    void missingBindingAndMissingIdentityCannotReportCurrentDevice() {
        when(identities.bindingId(actor)).thenReturn(null);
        assertThatThrownBy(() -> service.own(actor, 1, device)).hasMessage("INVENTORY_MINI_BINDING_REQUIRED");
        var admin = new RequisitionActorContext.Current(2, "admin", 3, 4, Set.of(Role.ASSET_ADMIN));
        when(actors.revalidateLocked(actor)).thenReturn(admin);
        var task = new InventorySynchronizationRepository.Task("IN_PROGRESS", 1, 2);
        when(reads.lockedTask(1)).thenReturn(task);
        when(reads.participants(1, 10, 0)).thenReturn(List.of(new InventorySynchronizationRepository.Participant(2, null)));
        var page = service.status(actor, 1, 1, 10);
        assertThat(page.items()).extracting(SealViews.SyncParticipant::reason).containsExactly("IDENTITY_DISABLED");
        String reason = ReflectionTestUtils.invokeMethod(service, "deviceReason", 1L, 2L, 3L,
                device.toString(), task, null, null);
        assertThat(reason).isEqualTo("IDENTITY_DISABLED");
    }
}
