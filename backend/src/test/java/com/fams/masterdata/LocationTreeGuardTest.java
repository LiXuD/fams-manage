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
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.CatalogReference;
import com.fams.product.contract.model.Location;
import com.fams.product.contract.model.LocationType;
import com.fams.product.contract.model.LocationUpdateRequest;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class LocationTreeGuardTest {
    private final LocationRepository locations = mock(LocationRepository.class);
    private final WarehouseRepository warehouses = mock(WarehouseRepository.class);
    private final CatalogWrites writes = mock(CatalogWrites.class);
    private final LocationService service = new LocationService(locations, warehouses, writes,
            mock(MasterDataFingerprint.class), new ObjectMapper(), Clock.systemUTC());
    private final UUID request = UUID.randomUUID();

    @Test
    void preexistingAncestorLoopCannotBlockReparentOrEnable() {
        when(locations.findForUpdate(1)).thenReturn(row(1, 2L, "DISABLED"));
        when(locations.findForUpdate(2)).thenReturn(row(2, 3L, "ACTIVE"));
        when(locations.findForUpdate(3)).thenReturn(row(3, 2L, "ACTIVE"))
                .thenReturn(row(3, 2L, "ACTIVE")).thenThrow(new AssertionError("repeated lock"));
        reject("LOCATION_CYCLE", () -> update(new LocationUpdateRequest().parentLocation(ref(2))));
        reject("LOCATION_CYCLE", () -> status(true));
        verify(locations, never()).changeStatus(anyLong(), anyLong(), anyString(), anyLong(), any());
    }

    @Test
    void parentReferenceMustExistMatchVersionAndBeActive() {
        when(locations.findForUpdate(1)).thenReturn(row(1, null, "ACTIVE"));
        var input = new LocationUpdateRequest().parentLocation(ref(2));
        reject("LOCATION_PARENT_NOT_FOUND", () -> update(input));
        when(locations.findForUpdate(2)).thenReturn(row(2, null, "DISABLED"));
        reject("LOCATION_PARENT_DISABLED", () -> update(input));
        reject("LOCATION_PARENT_VERSION_CONFLICT", () -> update(input.parentLocation(ref(2).version(4L))));
        reject("LOCATION_PARENT_VERSION_CONFLICT", () -> update(input.parentLocation(ref(2).version(null))));
        reject("MASTER_DATA_INVALID", () -> update(input.parentLocation(new CatalogReference())));
        reject("LOCATION_CYCLE", () -> update(input.parentLocation(ref(1))));
    }

    @Test
    void warehouseMoveCannotInvalidateChildrenOrRetainedParent() {
        when(locations.findForUpdate(1)).thenReturn(row(1, 2L, "ACTIVE"));
        var input = new LocationUpdateRequest().warehouse(ref(8)).code("B").name("移动").type(LocationType.BIN);
        reject("LOCATION_WAREHOUSE_NOT_FOUND", () -> update(input));
        when(warehouses.findForUpdate(8)).thenReturn(new WarehouseRow(8, "W", "仓", "", "DISABLED", 1));
        reject("LOCATION_WAREHOUSE_DISABLED", () -> update(input));
        reject("LOCATION_WAREHOUSE_VERSION_CONFLICT", () -> update(input.warehouse(ref(8).version(null))));
        input.warehouse(ref(8));
        when(warehouses.findForUpdate(8)).thenReturn(new WarehouseRow(8, "W", "仓", "", "ACTIVE", 1));
        when(locations.countChildren(1)).thenReturn(1L);
        reject("LOCATION_WAREHOUSE_MISMATCH", () -> update(input));
        when(locations.countChildren(1)).thenReturn(0L);
        when(locations.findForUpdate(2)).thenReturn(row(2, null, "ACTIVE"));
        reject("LOCATION_WAREHOUSE_MISMATCH", () -> update(input));
    }

    @Test
    void cannotEnableWithInactiveAncestorOrWarehouseAndCannotRepeatStatus() {
        reject("MASTER_DATA_NOT_FOUND", () -> status(true));
        when(locations.findForUpdate(1)).thenReturn(row(1, null, "ACTIVE"));
        reject("LOCATION_ALREADY_ENABLED", () -> status(true));
        when(locations.findForUpdate(1)).thenReturn(row(1, 2L, "DISABLED"));
        reject("LOCATION_ALREADY_DISABLED", () -> status(false));
        reject("LOCATION_PARENT_DISABLED", () -> status(true));
        when(locations.findForUpdate(2)).thenReturn(row(2, null, "DISABLED"));
        reject("LOCATION_PARENT_DISABLED", () -> status(true));
        when(locations.findForUpdate(2)).thenReturn(row(2, null, "ACTIVE"));
        reject("LOCATION_WAREHOUSE_DISABLED", () -> status(true));
        when(warehouses.findForUpdate(7)).thenReturn(new WarehouseRow(7, "W", "仓", "", "DISABLED", 1));
        reject("LOCATION_WAREHOUSE_DISABLED", () -> status(true));
    }

    @Test
    void replayPrecedesLockAndDoesNotRepeatWrites() {
        var result = mock(Location.class);
        when(writes.replay(eq(5L), anyString(), eq("key"), any(), eq(Location.class)))
                .thenReturn(Optional.of(result));
        assertThat(update(new LocationUpdateRequest())).isSameAs(result);
        assertThat(status(false)).isSameAs(result);
        verify(locations, never()).findForUpdate(anyLong());
    }

    private LocationRow row(long id, Long parent, String status) {
        return new LocationRow(id, "L", "库位", "BIN", parent, 1L, "ACTIVE", 7L, 1L, "ACTIVE", "", status, 1);
    }

    private CatalogReference ref(long id) {
        return new CatalogReference(Long.toString(id), 1L);
    }

    private Location update(LocationUpdateRequest input) {
        return service.update(5, 1, 1, input, "key", request);
    }

    private Location status(boolean enable) {
        return service.changeStatus(5, 1, 1, enable, "复核", "key", request);
    }

    private void reject(String code, Runnable change) {
        var failure = assertThrows(MasterDataOperationException.class, change::run);
        assertThat(failure.code()).isEqualTo(code);
    }

    @Test
    void explicitAndAbsentParentsBothReachGuardedWrite() {
        when(locations.findForUpdate(1)).thenReturn(row(1, null, "ACTIVE"));
        when(locations.findForUpdate(2)).thenReturn(row(2, null, "ACTIVE"));
        reject("MASTER_DATA_WRITE_CONFLICT", () -> update(new LocationUpdateRequest()));
        reject("MASTER_DATA_WRITE_CONFLICT", () -> update(new LocationUpdateRequest().parentLocation(ref(2))));
    }
}
