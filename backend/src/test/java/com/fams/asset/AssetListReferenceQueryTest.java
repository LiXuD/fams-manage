package com.fams.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext.Actor;
import com.fams.masterdata.AssetMasterDataPort;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AssetListReferenceQueryTest {
    @Test
    void fiftyAssetPageLoadsEachReferenceKindOnce() {
        AssetMapper mapper = mock(AssetMapper.class);
        List<AssetLedgerRow> rows = new ArrayList<>();
        for (long id = 1; id <= 50; id++) {
            AssetLedgerRow row = new AssetLedgerRow(
                    id, "A-" + id, "Asset " + id, 1L, null, null,
                    "IN_STOCK", "NORMAL", "ACTIVE", 0L, LocalDate.of(2026, 9, 29),
                    LocalDateTime.of(2026, 9, 29, 0, 0), 1L, 1L, null, null, null, null,
                    null, null, null, null, null, null, null, null,
                    1L, "worker", "STORAGE", 1L, 1L, null, null, null,
                    null, null, null, null, null);
            rows.add(row);
        }
        when(mapper.list(anyLong(), any(AssetSearchQuery.class), anyInt(), anyInt())).thenReturn(rows);
        when(mapper.count(anyLong(), any(AssetSearchQuery.class))).thenReturn(50L);
        when(mapper.referenceViews(any(AssetReferenceKind.class), anyList()))
                .thenReturn(List.of(new AssetReferenceRow(1L, 0L)));
        var service = new AssetService(new AssetRepository(mapper), mock(AssetMasterDataPort.class),
                mock(AssetSecretCodec.class), new ObjectMapper(), Clock.systemUTC(), "FAMS");
        var result = service.list(new Actor(1, "worker", true, false, "WAREHOUSE_OPERATOR", "test"),
                1, 50, AssetSearchRequest.fromParameters(Map.of()));
        assertEquals(50, result.getItems().size());
        verify(mapper).list(anyLong(), any(AssetSearchQuery.class), anyInt(), anyInt());
        verify(mapper).count(anyLong(), any(AssetSearchQuery.class));
        verify(mapper, times(4)).referenceViews(any(AssetReferenceKind.class), anyList());
        verifyNoMoreInteractions(mapper);
    }
}
