package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.masterdata.AssetMasterDataPort;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

class DailyOpeningBranchTest {
    private final AssetRepository assets = mock(AssetRepository.class);
    private final AssetMasterDataPort master = mock(AssetMasterDataPort.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final AssetDailyPublicationPort port = new AssetDailyPublicationPort(assets, mapper, master,
            mock(AssetSecretCodec.class), new ObjectMapper());
    private final AssetDailyPublicationPort.Context context = new AssetDailyPublicationPort.Context(
            UUID.randomUUID(), 2, 3, "operator", 4, LocalDate.EPOCH, Instant.EPOCH);

    @Test
    void allocatedCodeIsConsumedOnlyAfterDraftInsertAndBlankSerialBecomesAbsent() {
        when(master.reserveAssetCodes(1L, 1)).thenReturn(List.of(new AssetMasterDataPort.AllocatedAssetCode(8, "A1")));
        when(assets.insert(eq("A1"), any())).thenReturn(9L);
        var row = new AssetDailyPublicationPort.Row("", "设备", 1, 2, "M", "台", " ", 3, 4L);
        assertThat(port.create(row, context)).isEqualTo(new AssetDailyPublicationPort.Created(9L, "A1"));
        var order = inOrder(master, assets);
        var draft = ArgumentCaptor.forClass(AssetWrite.Draft.class);
        order.verify(assets).insert(eq("A1"), draft.capture());
        order.verify(master).markUsed(8L);
        assertThat(draft.getValue().card().serial).isNull();
        assertThat(draft.getValue().card().serialNormalized).isNull();
    }

    @Test
    void explicitCodeKeepsOriginalSerialAndNormalizesLookupOnly() {
        var row = new AssetDailyPublicationPort.Row("A2", "设备", 1, 2, "M", "台", "s1", 3, 4L);
        port.create(row, context);
        var draft = ArgumentCaptor.forClass(AssetWrite.Draft.class);
        verify(assets).insert(eq("A2"), draft.capture());
        assertThat(draft.getValue().card().serial).isEqualTo("s1");
        assertThat(draft.getValue().card().serialNormalized).isEqualTo("S1");
        verifyNoInteractions(master);
    }

    @Test
    void missingTagOrLostUpdateDoesNotDeleteTag() {
        reject();
        when(assets.tag(1)).thenReturn(new AssetTagRow("token", new byte[0], 0,
                LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC)));
        reject();
        verifyNoInteractions(mapper);
    }

    private void reject() {
        assertThatThrownBy(() -> port.cancel(1, context.batchId(), 3, "撤销", Instant.EPOCH))
                .hasMessage("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
    }
}
