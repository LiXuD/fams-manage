package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.Warehouse;
import com.fams.product.contract.model.WarehouseUpdateRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class WarehouseConflictTest {
    private final WarehouseRepository rows = mock(WarehouseRepository.class);
    private final CatalogWrites writes = mock(CatalogWrites.class);
    private final WarehouseService service = new WarehouseService(rows, writes, mock(MasterDataFingerprint.class),
            new ObjectMapper(), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    private final UUID id = UUID.randomUUID();

    @Test
    void replayCannotLockOrChangeWarehouseAgain() {
        var warehouse = mock(Warehouse.class);
        when(writes.replay(eq(3L), anyString(), eq("key"), any(), eq(Warehouse.class)))
                .thenReturn(Optional.of(warehouse));
        assertThat(update(new WarehouseUpdateRequest())).isSameAs(warehouse);
        assertThat(status(false)).isSameAs(warehouse);
        verifyNoInteractions(rows);
    }

    @Test
    void patchRetainsOmittedFieldsAndDetectsLostUpdate() {
        reject("MASTER_DATA_NOT_FOUND", () -> update(new WarehouseUpdateRequest()));
        when(rows.findForUpdate(1)).thenReturn(row(1, "ACTIVE"));
        reject("MASTER_DATA_WRITE_CONFLICT", () -> update(new WarehouseUpdateRequest()));
        verify(rows).update(1, 2, "W", "W", "仓库", "原说明", 3, Instant.EPOCH);
        var patch = new WarehouseUpdateRequest().code(" new ").name(" 新仓库 ").description("新说明");
        reject("MASTER_DATA_WRITE_CONFLICT", () -> update(patch));
        verify(rows).update(1, 2, "new", "NEW", "新仓库", "新说明", 3, Instant.EPOCH);
        verify(writes, never()).audit(anyLong(), any(), anyString(), anyLong(), any());
    }

    @Test
    void repeatedStatusOrOpenDependencyPreventsDeactivation() {
        when(rows.findForUpdate(1)).thenReturn(row(1, "DISABLED"));
        reject("WAREHOUSE_ALREADY_DISABLED", () -> status(false));
        when(rows.findForUpdate(1)).thenReturn(row(1, "ACTIVE"));
        reject("WAREHOUSE_ALREADY_ENABLED", () -> status(true));
        when(rows.findActiveLocationIdForUpdate(1)).thenReturn(null);
        when(rows.findActiveAssetReferenceIdForUpdate(1)).thenReturn(null);
        when(rows.findPlannedAssetReferenceIdForUpdate(1)).thenReturn(null);
        when(rows.findOpenInboundReferenceIdForUpdate(1)).thenReturn(8L);
        reject("WAREHOUSE_HAS_OPEN_INBOUND_REFERENCES", () -> status(false));
        verify(rows, never()).changeStatus(anyLong(), anyLong(), anyString(), anyLong(), any());
    }

    private WarehouseRow row(long id, String status) {
        return new WarehouseRow(id, "W", "仓库", "原说明", status, 2);
    }

    private Warehouse update(WarehouseUpdateRequest patch) {
        return service.update(3, 1, 2, patch, "key", id);
    }

    private Warehouse status(boolean enabled) {
        return service.changeStatus(3, 1, 2, enabled, "复核", "key", id);
    }

    private void reject(String expected, Runnable action) {
        assertThat(assertThrows(MasterDataOperationException.class, action::run).code()).isEqualTo(expected);
    }
}
