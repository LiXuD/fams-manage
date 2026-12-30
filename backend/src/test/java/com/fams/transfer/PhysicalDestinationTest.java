package com.fams.transfer;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetTransferPort;
import com.fams.auth.RequisitionActorContext;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class PhysicalDestinationTest {
    private static final Instant NOW = Instant.parse("2026-01-02T12:00:00Z");

    @ParameterizedTest
    @CsvSource({"true,user,0", "false,,0", "false,' ',0", "false,user,", "false,user,1", "false,user,-61"})
    void crossWarehouseMovementCannotBypassDestinationReceipt(boolean requiresReceipt, String receiver, Long offset) {
        var db = mock(JdbcTemplate.class);
        var reads = mock(TransferReadRepository.class);
        var assets = mock(AssetTransferPort.class);
        var service = new TransferService(db, reads, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC),
                null, assets, null);
        var request = mock(TransferReadRepository.Summary.class);
        when(request.createdAt()).thenReturn(LocalDateTime.ofInstant(NOW.minusSeconds(60), ZoneOffset.UTC));
        var item = mock(TransferReadRepository.Item.class);
        when(item.itemStatus()).thenReturn("READY");
        when(item.receiptRequired()).thenReturn(requiresReceipt);
        when(item.targetSnapshotJson()).thenReturn("""
                {"custodyType":"STORAGE","warehouseId":2,"locationId":3,"referenceVersions":{}}
                """);
        when(reads.lockedAssetIds(item)).thenReturn(List.of(1L));
        var original = mock(AssetTransferPort.Snapshot.class);
        when(original.storageWarehouseId()).thenReturn(1L);
        when(assets.snapshot(0, 0)).thenReturn(original);
        var input = new TransferController.Physical("A", "地址", "凭证", 1, receiver,
                offset == null ? null : NOW.plusSeconds(offset), true);
        var current = mock(RequisitionActorContext.Current.class);
        String code = requiresReceipt ? "TRANSFER_ACTUAL_RECEIVER_REQUIRED" : "TRANSFER_DESTINATION_RECEIPT_REQUIRED";
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "verifyDestination",
                item, original, input, request, current)).isInstanceOf(TransferFailure.class).hasMessage(code);
        verifyNoInteractions(db);
    }
}
