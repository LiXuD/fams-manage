package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ReturnStateGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetRepairPort port = new AssetRepairPort(db, json, null, null);

    @ParameterizedTest
    @CsvSource({"IN_USE,ACTIVE,NORMAL,PERSONAL", "UNDER_REPAIR,DRAFT,NORMAL,PERSONAL",
            "UNDER_REPAIR,ACTIVE,LOST,PERSONAL", "UNDER_REPAIR,ACTIVE,NORMAL,SHARED"})
    void returnRequiresUnchangedActiveRepairState(String lifecycle, String stage, String exception, String custody) {
        var row = mock(AssetRepairPort.AssetState.class);
        when(row.lifecycleStatus()).thenReturn(lifecycle);
        when(row.cardStage()).thenReturn(stage);
        when(row.exceptionStatus()).thenReturn(exception);
        when(row.custodyType()).thenReturn(custody);
        var source = json.createObjectNode().put("custodyType", "PERSONAL");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(AssetRepairPort.class,
                "requireReturnState", row, source))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("REPAIR_RETURN_TARGET_CHANGED");
    }

    @ParameterizedTest
    @CsvSource({"STORAGE,,,,false", "STORAGE,1,,,false", "STORAGE,1,2,,false",
            "PERSONAL,1,,,false", "PERSONAL,1,2,,false", "SHARED,1,2,3,false", "SHARED,1,2,3,true"})
    void activeLocationAloneDoesNotProveWarehouseOrEmployeeEligibility(
            String custody, Long location, Long responsible, Long organization, boolean manager) {
        var row = new AssetRepairPort.AssetState(1, "A", "设备", 1, "UNDER_REPAIR", custody, organization,
                4L, responsible, responsible, responsible, location, "位置", "ACTIVE", "NORMAL", null);
        when(db.queryForObject(contains("FROM fams_location"), eq(Long.class), eq(1L))).thenReturn(1L);
        when(db.queryForObject(contains("FROM fams_warehouse"), eq(Long.class), eq(2L), eq(1L))).thenReturn(0L);
        when(db.queryForObject(contains("FROM fams_employee"), eq(Long.class), eq(2L), eq(3L))).thenReturn(1L);
        when(db.queryForObject(contains("FROM fams_system_account"), eq(Long.class), eq(2L)))
                .thenReturn(manager ? 1L : 0L);
        if (manager) {
            assertThatCode(() -> ReflectionTestUtils.invokeMethod(port, "requireActiveTarget", row))
                    .doesNotThrowAnyException();
        } else {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(port, "requireActiveTarget", row))
                    .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
        }
    }
}
