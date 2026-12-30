package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.product.contract.model.WechatSubscriptionGrant;
import com.fams.product.contract.model.WechatSubscriptionGrantRequest;
import java.sql.ResultSet;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

class WechatGrantReplayTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);

    @ParameterizedTest
    @CsvSource({"PROGRESS,LOAN,true", "RETURN,LOAN,true", "RETURN,REPAIR,false",
            "INVENTORY_TASK,INVENTORY_TASK,true", "INVENTORY_TASK,REPAIR,false",
            "RECEIPT,TRANSFER_ITEM,true", "RECEIPT,LOAN,false", "UNKNOWN,LOAN,false"})
    void scenesOnlyAcceptSupportedBusinessTypes(String scene, String type, boolean expected) {
        Boolean matches = ReflectionTestUtils.invokeMethod(WechatSubscriptionService.class, "sceneMatches", scene, type);
        assertThat(matches).isEqualTo(expected);
    }

    @Test
    void registrationReplayPinsTemplateSceneBusinessAndId() {
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        when(actors.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(1, "user", 2, 3, Set.of()));
        var service = new WechatSubscriptionService(db, actors, null, Clock.systemUTC());
        var prior = new WechatSubscriptionGrant().templateId("template")
                .scene(WechatSubscriptionGrant.SceneEnum.fromValue("RETURN"))
                .businessType(WechatSubscriptionGrant.BusinessTypeEnum.fromValue("LOAN")).businessId("3");
        doReturn(List.of(prior)).when(db).query(contains("FROM fams_wechat_subscription_grant"),
                ArgumentMatchers.<RowMapper<?>>any(), any(Object[].class));
        var key = UUID.randomUUID();
        var input = new WechatSubscriptionGrantRequest().templateId("other")
                .scene(WechatSubscriptionGrantRequest.SceneEnum.fromValue("PROGRESS"))
                .businessType(WechatSubscriptionGrantRequest.BusinessTypeEnum.fromValue("REPAIR")).businessId("4");
        Runnable register = () -> service.register(actor, key, input);
        conflict(register);
        input.templateId("template");
        conflict(register);
        input.scene(WechatSubscriptionGrantRequest.SceneEnum.fromValue("RETURN"));
        conflict(register);
        input.businessType(WechatSubscriptionGrantRequest.BusinessTypeEnum.fromValue("LOAN"));
        conflict(register);
        assertThat(service.register(actor, key, input.businessId("3"))).isEqualTo(prior);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private void conflict(Runnable register) {
        assertThatThrownBy(register::run).hasMessage("WECHAT_SUBSCRIPTION_KEY_CONFLICT");
    }

    @Test
    void consumptionReplaysOnlyForSameDeliveryAndRejectsLostWrite() throws Exception {
        var queue = new NotificationDeliveryQueue(db, null, Clock.systemUTC());
        assertThat(queue.consumeGrant(1, "key")).isFalse();
        var row = mock(ResultSet.class);
        when(row.getString(1)).thenReturn("CONSUMED", "CONSUMED", "AVAILABLE");
        when(row.getString(2)).thenReturn("key");
        doAnswer(call -> java.util.Collections.singletonList(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("SELECT status, delivery_key"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        assertThat(queue.consumeGrant(1, "key")).isTrue();
        assertThat(queue.consumeGrant(1, "other")).isFalse();
        assertThat(queue.consumeGrant(1, "key")).isFalse();
        verify(db).update(contains("AND status = 'AVAILABLE'"), any(Object[].class));
    }
}
