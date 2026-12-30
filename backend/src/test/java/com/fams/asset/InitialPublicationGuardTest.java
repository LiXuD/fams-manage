package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.masterdata.AssetMasterDataPort;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class InitialPublicationGuardTest {
    private final AssetRepository repository = mock(AssetRepository.class);
    private final AssetMasterDataPort master = mock(AssetMasterDataPort.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final AssetInitialPublicationPort publication = new AssetInitialPublicationPort(
            mapper, repository, master, null, new ObjectMapper(), null, null, null, List.of());

    @Test
    void invalidContextAndCardIdentityNeverReserveOrInsert() {
        var row = mock(AssetInitialPublicationPort.InitialAsset.class);
        var context = mock(AssetInitialPublicationPort.Context.class);
        reject(null, context);
        reject(row, null);
        reject(row, context);
        when(context.actorId()).thenReturn(1L);
        when(context.sheetRow()).thenReturn(1);
        reject(row, context);
        when(context.sheetRow()).thenReturn(2);
        when(row.code()).thenReturn("A".repeat(129));
        reject(row, context);
        when(row.code()).thenReturn("A");
        for (String name : new String[] {null, " ", "字".repeat(257)}) {
            when(row.name()).thenReturn(name);
            reject(row, context);
        }
        verifyNoInteractions(mapper, master, repository);
    }

    private void reject(AssetInitialPublicationPort.InitialAsset row, AssetInitialPublicationPort.Context context) {
        assertThatThrownBy(() -> publication.create(row, context)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ASSET_IMPORT_ROW_INVALID");
    }
}
