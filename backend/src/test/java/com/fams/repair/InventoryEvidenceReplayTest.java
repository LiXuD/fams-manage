package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThatCode;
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

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class InventoryEvidenceReplayTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final InventoryRepairPort repairs = new InventoryRepairPort(null, db, json, Clock.systemUTC());

    @Test
    void onlyIdenticalEvidenceCanReplayWithoutAnotherInsert() {
        assertThatThrownBy(() -> attach("OTHER")).hasMessage("INVENTORY_REPAIR_SOURCE_INVALID");
        verifyNoInteractions(db);
        when(db.queryForList(contains("SELECT source_context_json"), eq(String.class), eq(1L), eq("2")))
                .thenReturn(List.of("{}")).thenReturn(List.of(json.writeValueAsString(evidence("LATE"))));
        assertThatThrownBy(() -> attach("LATE")).hasMessage("INVENTORY_REPAIR_EVIDENCE_CHANGED");
        assertThatCode(() -> attach("LATE")).doesNotThrowAnyException();
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private InventoryRepairPort.Evidence evidence(String kind) {
        return new InventoryRepairPort.Evidence(kind, "3", "2", "event", List.of(), null,
                "{}", Instant.EPOCH, "现场复核");
    }

    private void attach(String kind) {
        ReflectionTestUtils.invokeMethod(repairs, "attach", 1L, evidence(kind));
    }
}
