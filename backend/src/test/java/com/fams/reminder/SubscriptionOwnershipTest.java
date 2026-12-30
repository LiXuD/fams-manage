package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class SubscriptionOwnershipTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final WechatSubscriptionService subscriptions = new WechatSubscriptionService(db, null, null, Clock.systemUTC());
    private final RequisitionActorContext.Current current =
            new RequisitionActorContext.Current(1, "user", 2, 3, Set.of());

    @ParameterizedTest
    @CsvSource({"REQUISITION,fams_requisition,1", "LOAN,fams_loan,2", "REPAIR,fams_repair_request,1",
            "INVENTORY_TASK,fams_inventory_item,1", "REQUISITION_ALLOCATION,fams_requisition_allocation,2",
            "TRANSFER_ITEM,fams_transfer_item,2", "INBOUND,fams_inbound_processing_ownership,1"})
    void lookupUsesTheCorrectAccountOrEmployeeIdentity(String type, String table, long subject) {
        assertThat(owns(type)).isFalse();
        when(db.queryForList(contains(table), eq(Long.class), eq(4L), eq(subject))).thenReturn(List.of(4L));
        assertThat(owns(type)).isTrue();
    }

    @Test
    void unknownTypeCannotSelectABusinessTable() {
        assertThatThrownBy(() -> owns("UNKNOWN")).isInstanceOf(ReminderFailure.class)
                .hasMessage("WECHAT_SUBSCRIPTION_REQUEST_INVALID");
        verifyNoInteractions(db);
    }

    private boolean owns(String type) {
        return Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(subscriptions, "owns", current, type, 4L));
    }
}
