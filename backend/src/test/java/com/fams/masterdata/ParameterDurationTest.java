package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fams.product.contract.model.BusinessParameterSnapshot;
import com.fams.product.contract.model.NotificationEscalationThresholds;
import java.time.Clock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ParameterDurationTest {
    @ParameterizedTest
    @ValueSource(strings = {"adminDecisionDeadlineWorkdays", "warehouseClaimDeadlineWorkdays",
            "warehouseFirstExecutionDeadlineWorkdays", "handoverAcceptanceDeadlineNaturalDays",
            "notificationEscalationThresholds", "administratorUnreadHours", "onDutyWarehouseOperatorUnreadHours",
            "firstExecutionOverdueNaturalDays", "receiptDueUnreadHours"})
    void everyDurationIsRequiredAndStrictlyPositive(String field) {
        var thresholds = new NotificationEscalationThresholds().administratorUnreadHours(1)
                .onDutyWarehouseOperatorUnreadHours(1).firstExecutionOverdueNaturalDays(1).receiptDueUnreadHours(1);
        var snapshot = new BusinessParameterSnapshot().adminDecisionDeadlineWorkdays(1)
                .warehouseClaimDeadlineWorkdays(1).warehouseFirstExecutionDeadlineWorkdays(1)
                .handoverAcceptanceDeadlineNaturalDays(1).notificationEscalationThresholds(thresholds);
        var service = new BusinessParameterService(null, null, null, new ObjectMapper(), Clock.systemUTC());
        Object target = field.endsWith("Hours") || field.equals("firstExecutionOverdueNaturalDays")
                ? thresholds : snapshot;
        ReflectionTestUtils.setField(target, field, null);
        reject(service, snapshot);
        if (!field.equals("notificationEscalationThresholds")) {
            ReflectionTestUtils.setField(target, field, 0);
            reject(service, snapshot);
        }
    }

    private void reject(BusinessParameterService service, BusinessParameterSnapshot snapshot) {
        var error = assertThrows(MasterDataOperationException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "requirePositiveDurations", snapshot));
        assertThat(error.code()).isEqualTo("BUSINESS_PARAMETER_DURATION_INVALID");
    }
}
