package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.business.InitialBorrowingPort;
import com.fams.business.InitialRepairPort;
import com.fams.business.InitialScrapPort;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;

class InitialRollbackContractTest {
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final InitialRepairPort repairs = mock(InitialRepairPort.class);
    private final InitialBorrowingPort loans = mock(InitialBorrowingPort.class);
    private final InitialScrapPort scraps = mock(InitialScrapPort.class);
    private final UUID batch = UUID.randomUUID();
    private final AssetInitialPublicationPort port = new AssetInitialPublicationPort(
            mapper, null, null, null, new ObjectMapper(), loans, scraps, repairs, List.of());

    @ParameterizedTest
    @CsvSource({"DRAFT,INITIAL_IMPORT,0", "ACTIVE,OTHER,0", "ACTIVE,INITIAL_IMPORT,1", "ACTIVE,INITIAL_IMPORT,0"})
    void missingChangedOrUntaggedCardsCannotCancelDownstreamWork(String stage, String source, long version) {
        reject();
        card(stage, source, version);
        reject();
        verifyNoInteractions(repairs, loans, scraps);
        verify(mapper, never()).deleteTag(1);
    }

    @Test
    void failedCardCancellationDoesNotPublishSuccessEvent() {
        card("ACTIVE", "INITIAL_IMPORT", 0);
        var time = LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);
        when(mapper.tag(1)).thenReturn(new AssetTagRow("tag", new byte[0], 0, time));
        reject();
        var order = inOrder(repairs, loans, scraps, mapper);
        order.verify(repairs).cancel(1, batch, 2, Instant.EPOCH);
        order.verify(loans).cancel(1, batch, Instant.EPOCH);
        order.verify(scraps).cancel(1, batch, Instant.EPOCH);
        order.verify(mapper).archiveTag(1, "tag", Instant.EPOCH, Instant.EPOCH, "INITIAL_IMPORT_ROLLBACK");
        order.verify(mapper).deleteTag(1);
        order.verify(mapper).cancelInitial(1, "回滚", 2, Instant.EPOCH);
        verify(mapper, never()).event(anyLong(), anyString(), any(), anyString(), anyLong());
    }

    private void card(String stage, String source, long version) {
        var row = mock(AssetLedgerRow.class);
        when(row.cardStage()).thenReturn(stage);
        when(row.sourceText()).thenReturn(source);
        when(row.version()).thenReturn(version);
        when(mapper.lock(1)).thenReturn(row);
    }

    private void reject() {
        assertThatThrownBy(() -> port.cancel(1, batch, 2, "回滚", Instant.EPOCH))
                .isInstanceOf(IllegalStateException.class).hasMessage("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
    }
}
