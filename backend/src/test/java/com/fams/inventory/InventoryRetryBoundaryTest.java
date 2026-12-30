package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

class InventoryRetryBoundaryTest {
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final UUID key = UUID.randomUUID();
    private final CannotAcquireLockException first = new CannotAcquireLockException("first");

    @Test
    void retryLateDecisionWithSameActorVersionAndIdempotencyKey() {
        var late = mock(InventoryLateService.class);
        var controller = new InventoryLateController(late, actors);
        var input = mock(InventoryLateInput.class);
        var receipt = mock(InventoryViews.InventoryLateDecisionReceipt.class);
        when(actors.capture()).thenReturn(actor);
        when(late.decide(actor, 1, 2, 3, key, input)).thenThrow(first).thenReturn(receipt);
        assertThat(controller.decide(1, 2, key, 3, input)).isSameAs(receipt);
        verify(late, times(2)).decide(actor, 1, 2, 3, key, input);
        verify(actors).capture();
    }

    @Test
    void repeatedDamageConflictPropagatesSecondException() {
        var damage = mock(InventoryLateDamageService.class);
        var controller = new InventoryLateDamageController(damage, actors);
        var input = mock(InventoryLateDamageInput.class);
        var second = new CannotAcquireLockException("second");
        when(actors.capture()).thenReturn(actor);
        when(damage.decide(actor, 1, 2, 3, key, input)).thenThrow(first, second);
        assertThatThrownBy(() -> controller.decide(1, 2, key, 3, input)).isSameAs(second);
        verify(damage, times(2)).decide(actor, 1, 2, 3, key, input);
        verify(actors).capture();
    }

    @Test
    void sealingRetriesLockConflictButNeverIntegrityViolation() {
        var sealing = mock(InventorySealService.class);
        var controller = new InventorySealController(sealing, actors);
        var input = mock(InventorySealInput.class);
        var invalid = new DataIntegrityViolationException("invalid");
        var receipt = mock(SealViews.SealReceipt.class);
        when(actors.capture()).thenReturn(actor);
        when(sealing.seal(actor, 1, 2, key, input)).thenThrow(first).thenReturn(receipt);
        when(sealing.seal(actor, 1, 3, key, input)).thenThrow(invalid);
        assertThat(controller.seal(1, key, 2, input)).isSameAs(receipt);
        assertThatThrownBy(() -> controller.seal(1, key, 3, input)).isSameAs(invalid);
        verify(sealing, times(2)).seal(actor, 1, 2, key, input);
        verify(sealing).seal(actor, 1, 3, key, input);
        verify(actors, times(2)).capture();
    }

    @Test
    void observationIdentityMismatchStopsBeforeSubmission() {
        var observations = mock(InventoryObservationService.class);
        var controller = new InventoryObservationController(observations, actors);
        var input = mock(InventoryObservationInput.Observation.class);
        when(input.eventId()).thenReturn(key);
        when(input.assignmentVersion()).thenReturn(2L);
        assertThatThrownBy(() -> controller.submit(1, UUID.randomUUID(), 2, input))
                .hasMessage("INVENTORY_EVENT_REQUEST_IDENTITY");
        assertThatThrownBy(() -> controller.submit(1, key, 3, input))
                .hasMessage("INVENTORY_EVENT_REQUEST_IDENTITY");
        verifyNoInteractions(observations, actors);
    }
}
