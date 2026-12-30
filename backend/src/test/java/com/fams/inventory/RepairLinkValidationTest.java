package com.fams.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.inventory.InventoryDifferenceInput.Damage;
import com.fams.inventory.InventoryRepairDecision.Kind;
import com.fams.inventory.InventoryRepairDecision.Request;
import com.fams.inventory.InventoryRepairDecision.Source;
import com.fams.repair.InventoryRepairPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.ObjectMapper;

class RepairLinkValidationTest {
    private static final Instant NOW = Instant.parse("2026-01-02T00:00:00Z");
    private final InventoryRepairPort port = mock(InventoryRepairPort.class);
    private final InventoryRepairDecision decisions = new InventoryRepairDecision(
            port, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));

    @ParameterizedTest
    @CsvSource({"LINK_REPAIR,,0", "LINK_REPAIR,12,", "UNKNOWN,12,0"})
    void requiresKnownOperationAndVersionedRepair(String method, Long repair, Long version) {
        var damage = new Damage(repair, version, NOW, null, null, true, true);
        reject(Kind.CONDITION, method, damage, "INVENTORY_REPAIR_LINK_REQUIRED");
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void bothSourcesRequireIndependentPhysicalAndTimeChecks(Kind kind) {
        String code = "INVENTORY_REPAIR_VERIFICATION_REQUIRED";
        reject(kind, "LINK_REPAIR", null, code);
        reject(kind, "LINK_REPAIR", new Damage(12L, 0L, NOW, null, null, false, true), code);
        reject(kind, "LINK_REPAIR", new Damage(12L, 0L, NOW, null, null, true, false), code);
        reject(kind, "LINK_REPAIR", new Damage(12L, 0L, null, null, null, true, true), code);
    }

    private void reject(Kind kind, String method, Damage damage, String code) {
        var source = new Source(kind, 1, 2, "event", LocalDateTime.ofInstant(NOW, ZoneOffset.UTC), "{}");
        var request = new Request(method, 4L, damage, "verified");
        var actor = mock(Actor.class);
        var key = UUID.randomUUID();
        var failure = assertThrows(InventoryFailure.class, () -> decisions.apply(actor, 3, key, null, source, request));
        assertEquals(400, failure.status());
        assertEquals(code, failure.getMessage());
        verifyNoInteractions(port);
    }
}
