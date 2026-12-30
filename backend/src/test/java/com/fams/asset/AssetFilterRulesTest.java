package com.fams.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fams.masterdata.AssetMasterDataPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AssetFilterRulesTest {
    private final AssetRepository assets = mock(AssetRepository.class);
    private final AssetService service = new AssetService(assets, mock(AssetMasterDataPort.class),
            mock(AssetSecretCodec.class), new ObjectMapper(),
            Clock.fixed(Instant.parse("2026-12-24T12:00:00Z"), ZoneOffset.UTC), "test");

    @Test
    void eachTypedFilterReachesTheCorrectSlotWithoutChangingTheSearchWindow() {
        var values = new LinkedHashMap<String, String>();
        values.put("assetCode", " A-1 ");
        values.put("name", " Unit ");
        values.put("serialNumber", " xy ");
        values.put("assetCategoryId", "11");
        values.put("warehouseId", "12");
        values.put("locationId", "13");
        values.put("organizationId", "14");
        values.put("usingOrganizationId", "15");
        values.put("responsibleEmployeeId", "16");
        values.put("departmentResponsibleEmployeeId", "17");
        values.put("lifecycle", "IN_STOCK");
        values.put("exception", "NORMAL");
        values.put("usageMode", "PERSONAL");
        values.put("inboundDateFrom", "2026-01-01");
        values.put("inboundDateTo", "2026-01-02");
        values.put("lastInventoryDateFrom", "2026-01-03");
        values.put("lastInventoryDateTo", "2026-01-04");
        values.put("longUninventoried", "false");
        values.put("inventoryBefore", "2026-01-05");
        values.put("currentProcessorId", " 18 ");
        values.put("businessReference", " DOC-1 ");
        values.put("borrowOverdue", "true");
        var result = service.filters(AssetSearchRequest.fromParameters(values));
        LocalDate start = LocalDate.of(2026, 1, 1);
        assertEquals(new AssetSearchQuery("A-1", "Unit", "XY", 11L, "IN_STOCK", "NORMAL", "PERSONAL",
                12L, 13L, 14L, 15L, 16L, 17L, start, start.plusDays(1), start.plusDays(2), start.plusDays(3),
                start.plusDays(4), false, 18L, new AssetSearchQuery.BusinessReference(0, "DOC-1"),
                new AssetSearchQuery.BorrowOverdue(true, LocalDate.of(2026, 12, 23),
                        LocalDate.of(2026, 12, 25), "{}"), values.keySet()), result);
        assertThrows(UnsupportedOperationException.class, () -> result.filterFields().clear());
    }

    @Test
    void invalidBooleanOrAbsentCutoffFailsBeforeRepositoryAccess() {
        for (var fields : List.of(Map.of("borrowOverdue", "TRUE"), Map.of("longUninventoried", "yes"),
                Map.of("longUninventoried", "false"), Map.of("currentProcessorId", "0"), Map.of("unknown", "x"))) {
            var failure = assertThrows(AssetOperationException.class,
                    () -> service.filters(AssetSearchRequest.fromParameters(fields)));
            assertEquals("ASSET_FILTER_INVALID", failure.code());
        }
        verifyNoInteractions(assets);
    }

    @Test
    void anEarlierBadCriterionCannotBeHiddenByALaterValue() {
        var fields = List.of(new AssetSearchRequest.Criterion(AssetSearchRequest.Field.WAREHOUSE, "wrong"),
                new AssetSearchRequest.Criterion(AssetSearchRequest.Field.WAREHOUSE, "2"));
        assertEquals(404, assertThrows(AssetOperationException.class,
                () -> service.filters(new AssetSearchRequest(fields))).status());
        assertFalse(service.filters(AssetSearchRequest.fromParameters(Map.of("page", "1"))).filterFields()
                .contains("page"));
    }
}
