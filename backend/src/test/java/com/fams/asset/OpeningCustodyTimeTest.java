package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.business.InitialRepairPort;
import com.fams.business.InitialScrapPort;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class OpeningCustodyTimeTest {
    private final AssetInitialPublicationPort publication = new AssetInitialPublicationPort(
            null, null, null, null, new ObjectMapper(), null, null, null, List.of());
    private final AssetInitialPublicationPort.InitialAsset asset = mock(AssetInitialPublicationPort.InitialAsset.class);
    private final AssetInitialPublicationPort.Context context = mock(AssetInitialPublicationPort.Context.class);

    @ParameterizedTest
    @CsvSource({"false,REPAIR", "true,LOSS"})
    void borrowingMayStartOnLocalEventDateButNotAfter(boolean loss, String kind) {
        when(context.timezone()).thenReturn("Asia/Shanghai");
        var midnight = Instant.parse("2026-01-01T16:00:00Z");
        if (loss) {
            var facts = mock(InitialScrapPort.LossFacts.class);
            when(asset.lossFacts()).thenReturn(facts);
            when(facts.lastSeenAt()).thenReturn(midnight);
        } else {
            var facts = mock(InitialRepairPort.Facts.class);
            when(asset.repairFacts()).thenReturn(facts);
            when(facts.acceptedAt()).thenReturn(midnight);
        }
        when(asset.borrowedDate()).thenReturn(LocalDate.of(2026, 1, 2));
        assertThat(custody("借出", loss)).isEqualTo("PERSONAL");
        when(asset.borrowedDate()).thenReturn(LocalDate.of(2026, 1, 3));
        assertThatThrownBy(() -> custody("借出", loss)).isInstanceOf(IllegalStateException.class)
                .hasMessage("ASSET_IMPORT_INITIAL_" + kind + "_BORROW_TIME_INVALID");
        assertThat(custody("在用公用", loss)).isEqualTo("SHARED");
    }

    @Test
    void unknownOpeningCannotDefaultToPersonalCustody() {
        assertThatThrownBy(() -> custody("未知", false)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ASSET_IMPORT_ROW_INVALID");
    }

    private String custody(String opening, boolean loss) {
        return ReflectionTestUtils.invokeMethod(publication, "openingCustody", asset, opening, context, loss);
    }
}
