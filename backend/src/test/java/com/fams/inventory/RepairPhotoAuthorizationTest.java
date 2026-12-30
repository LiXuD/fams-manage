package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.RequisitionActorContext;
import com.fams.repair.InventoryRepairPort;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class RepairPhotoAuthorizationTest {
    private final InventoryRepairPort repairs = mock(InventoryRepairPort.class);
    private final AttachmentEvidencePort files = mock(AttachmentEvidencePort.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryRepairPhotoReadService service =
            new InventoryRepairPhotoReadService(repairs, files, db, new ObjectMapper());
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final UUID object = UUID.randomUUID();

    @Test
    void grantRequiresMatchingFrozenAndCurrentPhotoMembership() throws Exception {
        String facts = "{\"photoIds\":[\"" + object + "\"]}";
        when(repairs.evidence(actor, 1, 2)).thenReturn(evidence(List.of(), facts));
        reject("INVENTORY_REPAIR_PHOTO_NOT_FOUND");
        verifyNoInteractions(db, files);
        when(repairs.evidence(actor, 1, 2)).thenReturn(evidence(List.of(object), facts));
        reject("INVENTORY_REPAIR_SOURCE_CHANGED");
        var source = mock(ResultSet.class);
        when(source.getLong("id")).thenReturn(7L);
        when(source.getString("facts_json")).thenReturn("{}", "{}", facts);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(source, 0)))
                .when(db).query(contains("FROM fams_inventory_observation"), ArgumentMatchers.<RowMapper<?>>any(),
                        eq(2L), eq("3"), eq("event"));
        reject("INVENTORY_REPAIR_SOURCE_CHANGED");
        when(repairs.evidence(actor, 1, 2)).thenReturn(evidence(List.of(object), "{}"));
        reject("INVENTORY_REPAIR_PHOTO_NOT_FOUND");
        verifyNoInteractions(files);
        when(repairs.evidence(actor, 1, 2)).thenReturn(evidence(List.of(object), facts));
        service.grant(actor, 1, 2, object);
        verify(files).grant(eq("INVENTORY_EVENT"), eq(7L), any());
    }

    private InventoryRepairPort.Evidence evidence(List<UUID> ids, String snapshot) {
        return new InventoryRepairPort.Evidence("CONDITION", "3", "2", "event", ids, null, snapshot,
                Instant.EPOCH, "复核依据");
    }

    private void reject(String code) {
        assertThatThrownBy(() -> service.grant(actor, 1, 2, object)).isInstanceOf(InventoryFailure.class)
                .hasMessage(code);
    }
}
