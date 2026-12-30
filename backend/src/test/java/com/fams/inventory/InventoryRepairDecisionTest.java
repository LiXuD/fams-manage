package com.fams.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.inventory.InventoryDifferenceInput.Damage;
import com.fams.inventory.InventoryRepairDecision.Kind;
import com.fams.inventory.InventoryRepairDecision.Request;
import com.fams.inventory.InventoryRepairDecision.Source;
import com.fams.repair.InventoryRepairPort;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

class InventoryRepairDecisionTest {
    private static final Instant NOW = Instant.parse("2026-12-20T01:02:03.456Z");
    private static final UUID KEY = UUID.fromString("c7001000-1020-4098-90dd-23fbbda91234");
    private static final UUID PHOTO = UUID.fromString("309d8300-390f-41d4-b807-b3486f70022a");
    private final InventoryRepairPort port = mock(InventoryRepairPort.class);
    private final Actor actor = mock(Actor.class);
    private final InventoryRepairDecision decisions = new InventoryRepairDecision(
            port, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));

    @ParameterizedTest
    @EnumSource(Kind.class)
    void creationPreservesSourceSpecificIdempotencyAndTextRules(Kind kind) {
        var source = source(kind, "{\"photoIds\":[\"" + PHOTO + "\"]}");
        var key = kind == Kind.LATE
                ? UUID.nameUUIDFromBytes(("inventory-late-damage:1:2:" + KEY).getBytes(StandardCharsets.UTF_8))
                : KEY;
        var expectedFault = kind == Kind.LATE ? "broken" : " broken ";
        var evidence = ArgumentCaptor.forClass(InventoryRepairPort.Evidence.class);
        decisions.apply(actor, 3L, KEY, null, source, request(NOW));
        verify(port).create(eq(actor), eq(key), eq(3L), eq(4L), eq(expectedFault), eq("HIGH"), evidence.capture());
        var original = evidence.getValue();
        assertEquals(kind.name(), original.sourceKind());
        assertEquals(source.factsJson(), original.originalFactsJson());
        assertEquals(List.of(PHOTO), original.photoIds());
        assertEquals(NOW.toString(), original.originalObservedAt());
        assertEquals(kind == Kind.LATE ? "verified fault" : " verified fault ", original.verificationEvidence());
    }

    @Test
    void verificationRejectsFutureAndSubMillisecondTimesBeforeOpeningRepair() {
        for (Instant invalid : List.of(NOW.plusMillis(1), NOW.minusNanos(1))) {
            var failure = assertThrows(InventoryFailure.class, () ->
                    decisions.apply(actor, 3L, KEY, null, source(Kind.LATE, "{}"), request(invalid)));
            assertEquals("INVENTORY_REPAIR_VERIFICATION_REQUIRED", failure.getMessage());
        }
        verifyNoInteractions(port);
    }

    @Test
    void missingOriginalPhotoBlocksLateCaseOnly() {
        var failure = assertThrows(InventoryFailure.class, () ->
                decisions.apply(actor, 3L, KEY, null, source(Kind.LATE, "{}"), request(NOW)));
        assertEquals(409, failure.status());
        assertEquals("INVENTORY_REPAIR_ORIGINAL_PHOTO_REQUIRED", failure.getMessage());
        verifyNoInteractions(port);
        decisions.apply(actor, 3L, KEY, null, source(Kind.CONDITION, "{}"), request(NOW));
        verify(port).create(eq(actor), eq(KEY), eq(3L), eq(4L), eq(" broken "), eq("HIGH"), any());
    }

    @Test
    void refreshUsesOnlyExistingRepairAndPreservesPortFailure() {
        var request = new Request("REFRESH_REPAIR", 4L, null, "verified");
        var source = source(Kind.LATE, "{}");
        var missing = assertThrows(InventoryFailure.class,
                () -> decisions.apply(actor, 3L, KEY, null, source, request));
        assertEquals(409, missing.status());
        when(port.progress(actor, 7L, 3L)).thenThrow(new InventoryRepairPort.Failure(403, "REPAIR_FORBIDDEN"));
        var failure = assertThrows(InventoryFailure.class,
                () -> decisions.apply(actor, 3L, KEY, 7L, source, request));
        assertEquals(403, failure.status());
        assertEquals("REPAIR_FORBIDDEN", failure.getMessage());
    }

    @Test
    void progressClosesOnlyCompletedWorkAndReopensRejectedOrCancelledWork() {
        assertEquals("CLOSED", InventoryRepairDecision.progressStatus("COMPLETED"));
        assertEquals("OPEN", InventoryRepairDecision.progressStatus("CANCELLED"));
        assertEquals("OPEN", InventoryRepairDecision.progressStatus("REJECTED"));
        assertEquals("PROCESSING", InventoryRepairDecision.progressStatus("WAREHOUSE_PROCESSING"));
    }

    private Source source(Kind kind, String facts) {
        return new Source(kind, 1, 2, "event", LocalDateTime.ofInstant(NOW, ZoneOffset.UTC), facts);
    }

    private Request request(Instant discovery) {
        return new Request("FORMAL_REPAIR", 4L,
                new Damage(null, null, discovery, " broken ", "HIGH", true, true), " verified fault ");
    }
}
