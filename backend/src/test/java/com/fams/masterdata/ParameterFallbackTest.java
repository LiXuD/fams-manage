package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.BusinessParameterSnapshot;
import java.time.Clock;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ParameterFallbackTest {
    private final BusinessParameterRepository repository = mock(BusinessParameterRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final BusinessParameterService service = new BusinessParameterService(
            repository, null, null, json, Clock.systemUTC());

    @Test
    void missingVersionUsesZoneFallbackButCannotSupplyParameters() {
        when(repository.state()).thenReturn(null, null, new BusinessParameterState(1, null));
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(service::current).isInstanceOf(MasterDataOperationException.class);
            assertThat(service.currentZoneOrDefault().getId()).isEqualTo("Asia/Shanghai");
        }
    }

    @Test
    void invalidCalendarAndMissingZoneFailValidation() {
        var calendar = json.createObjectNode().put("workWeek", "MONDAY");
        assertThat(BusinessCalendar.isWorkday(calendar, LocalDate.of(2026, 1, 5))).isFalse();
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "assertUnique", calendar.get("workWeek")))
                .hasMessageContaining("arrays");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "requireTimezone",
                new BusinessParameterSnapshot().timezone(null))).isInstanceOf(MasterDataOperationException.class);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "requireOne", 0))
                .isInstanceOf(MasterDataOperationException.class);
    }
}
