package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetScrapPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;

class CorrectionLocationAccessTest {
    private final ScrapReadRepository repository = mock(ScrapReadRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final ScrapReadRows.RequestRow row = mock(ScrapReadRows.RequestRow.class);
    private final ScrapReadService service = new ScrapReadService(repository, new ObjectMapper(), actors,
            mock(AssetScrapPort.class), Clock.systemUTC());

    @BeforeEach
    void visibleToAdmin() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN)));
        when(repository.visible(any(), eq(1L))).thenReturn(row);
        when(row.id()).thenReturn(1L);
    }

    @ParameterizedTest
    @CsvSource({"REPAIR,false", "STANDALONE,true"})
    void correctionBinRequiresStandaloneRequestWithoutActiveCorrection(String source, boolean active) {
        when(row.requestStatus()).thenReturn("RESTORE_REQUIRED");
        when(row.sourceType()).thenReturn(source);
        when(repository.activeCorrection(1)).thenReturn(active);
        deny();
    }

    @Test
    void reversalBinIsAvailableOnlyWhilePendingAndNotAlreadyRequested() {
        when(row.requestStatus()).thenReturn("EXECUTED");
        when(row.sourceType()).thenReturn("STANDALONE");
        when(repository.activeReversal(1)).thenReturn(true, false);
        deny();
        deny();
        when(repository.pendingDisposition(1)).thenReturn(true);
        assertThat(service.catalog(actor, 1, "bin", 2, 10).page()).isEqualTo(2);
        verify(repository).choices("bin", 10, 10L);
    }

    private void deny() {
        assertThatThrownBy(() -> service.catalog(actor, 1, "bin", 2, 10)).hasMessage("SCRAP_PROCESSOR_REQUIRED");
        verify(repository, never()).choices("bin", 10, 10L);
    }
}
