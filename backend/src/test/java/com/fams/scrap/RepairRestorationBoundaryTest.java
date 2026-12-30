package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class RepairRestorationBoundaryTest extends ScrapReviewFixture {
    @ParameterizedTest
    @CsvSource({"false,false,false", "true,true,false", "true,false,true"})
    void incompleteRestorationNeverReopensRepair(boolean assigned, boolean factory, boolean attemptAsset) {
        var request = mock(ScrapReviewRepository.Request.class);
        when(request.id()).thenReturn(1L);
        when(request.assetId()).thenReturn(2L);
        when(request.sourceBusinessId()).thenReturn(3L);
        when(request.processorAccountId()).thenReturn(assigned ? 5L : null);
        var source = json.createObjectNode();
        source.putObject("repairEvidence").put("repairVersion", 4);
        when(repairs.canRestoreFromScrap(3, 4, 2, 6, 5, null)).thenReturn(true);
        Boolean restored = ReflectionTestUtils.invokeMethod(service, "restoreRepair",
                actor, current, request, 6L, 7L, source, NOW, factory);
        assertThat(restored).isFalse();
        org.mockito.Mockito.verify(assets, org.mockito.Mockito.times(attemptAsset ? 1 : 0))
                .restoreRepair(2, 6, 1, source, 5, NOW, factory);
        org.mockito.Mockito.verify(repairs, org.mockito.Mockito.never())
                .restoreFromScrap(actor, current, 3, 4, 2, 1, 7, 7, 5, factory);
    }

    @org.junit.jupiter.api.Test
    void missingRepairVersionStopsBeforeEitherDomainIsTouched() {
        var request = mock(ScrapReviewRepository.Request.class);
        Boolean restored = ReflectionTestUtils.invokeMethod(service, "restoreRepair",
                actor, current, request, 6L, 7L, json.createObjectNode(), NOW, false);
        assertThat(restored).isFalse();
        org.mockito.Mockito.verifyNoInteractions(repairs, assets);
    }
}
