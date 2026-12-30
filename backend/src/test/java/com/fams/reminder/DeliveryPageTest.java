package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class DeliveryPageTest {
    @ParameterizedTest
    @CsvSource({"REQUISITION_ALLOCATION,requests", "LOAN,loans", "INVENTORY_TASK,inventory-tasks",
            "TRANSFER_ITEM,transfer-receipts", "INBOUND,receipts", "REPAIR_FACTORY_ROUND,repairs",
            "SCRAP,scrap-requests", "LOST_REPORT,loss-reports", "UNKNOWN,messages"})
    void reminderPointsToBusinessPageOrMessageCenter(String business, String page) {
        String path = ReflectionTestUtils.invokeMethod(NotificationDeliveryWorker.class, "page", business);
        assertThat(path).isEqualTo("pages/" + page + "/index");
    }
}
