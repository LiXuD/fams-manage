package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetInventoryReadPort;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ObservationDifferencesTest {
    private static final String ORIGINAL = """
            {"locationId":"1","custodyType":"SHARED","departmentResponsibleEmployeeId":"2"}
            """;

    @ParameterizedTest
    @CsvSource({"1,2,,,", "1,2,' ',' ',", "1,2,other,,RESPONSIBILITY", "1,2,,unknown,UNKNOWN",
            "1,3,,,RESPONSIBILITY", "1,,,,RESPONSIBILITY", ",2,,,LOCATION"})
    void sharedCustodyUsesDepartmentResponsibleEmployeeAndIgnoresBlankHints(
            Long location, Long employee, String hint, String unknown, String expected) {
        var facts = new InventoryObservationInput.Facts(location, null, "SHARED", employee, hint, "GOOD", unknown, null);
        assertThat(compare(facts, ORIGINAL)).isEqualTo(expected == null ? List.of() : List.of(expected));
    }

    @Test
    void movementIsReportedOnceAlongsideIndependentPhysicalDifferences() {
        var facts = new InventoryObservationInput.Facts(9L, null, "PERSONAL", 3L, null, "DAMAGED", "原因", null);
        var expected = List.of("LOCATION", "USAGE_MODE", "RESPONSIBILITY", "CONDITION", "UNKNOWN", "PERIOD_MOVEMENT");
        assertThat(compare(facts, null)).isEqualTo(expected);
        assertThat(compare(facts, "{}")).isEqualTo(expected);
    }

    private List<String> compare(InventoryObservationInput.Facts facts, String current) {
        var assets = mock(AssetInventoryReadPort.class);
        var service = new InventoryObservationService(null, null, null, new ObjectMapper(), null, null,
                assets, Clock.systemUTC(), null, null);
        var item = mock(InventoryTaskRepository.Item.class);
        when(item.snapshotJson()).thenReturn(ORIGINAL);
        when(item.assetId()).thenReturn(1L);
        when(assets.currentSnapshot(1)).thenReturn(current);
        var observation = mock(InventoryObservationInput.Observation.class);
        when(observation.actual()).thenReturn(facts);
        return ReflectionTestUtils.invokeMethod(service, "differences", item, observation);
    }
}
