package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.MiniNotificationSmsPort;
import com.fams.job.DurableJobService;
import com.fams.masterdata.NotificationChannelConfigPort;
import com.fams.masterdata.NotificationChannelConfigPort.Templates;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;

class DeliveryPollingTest {
    private final DurableJobService jobs = mock(DurableJobService.class);
    private final NotificationDeliveryQueue queue = mock(NotificationDeliveryQueue.class);
    private final MiniNotificationSmsPort sms = mock(MiniNotificationSmsPort.class);
    private final WechatSubscriptionPort wechat = mock(WechatSubscriptionPort.class);
    private final NotificationChannelConfigPort channels = mock(NotificationChannelConfigPort.class);

    @Test
    void disablingTemplatesStopsPollingBeforeClaim() {
        var both = new Templates("sms", "wechat");
        when(channels.currentTemplates()).thenReturn(both, Templates.unconfigured(), both, Templates.unconfigured());
        worker().poll();
        verify(queue).enqueue("sms");
        verify(queue).enqueueWechat("wechat");
        verifyNoInteractions(jobs, sms, wechat);
    }

    @Test
    void malformedTemplateNamesNeverQueueNotifications() {
        when(channels.currentTemplates()).thenReturn(new Templates("contains space", "X".repeat(81)));
        worker().poll();
        verifyNoInteractions(queue, jobs, sms, wechat);
    }

    @Test
    void continuousBacklogIsLimitedToOneHundredClaimsPerChannel() {
        when(channels.currentTemplates()).thenReturn(new Templates("sms", "wechat"));
        var claim = mock(DurableJobService.Claim.class);
        var lease = Duration.ofMinutes(2);
        when(jobs.claim(anyString(), anyString(), eq(lease))).thenReturn(Optional.of(claim));

        worker().poll();

        verify(jobs, times(100)).claim(eq(NotificationDeliveryQueue.KIND), anyString(), eq(lease));
        verify(jobs, times(100)).claim(eq(NotificationDeliveryQueue.WECHAT_KIND), anyString(), eq(lease));
        verify(jobs, times(200)).fail(claim, "RECIPIENT_UNAVAILABLE_OR_READ", false);
        verifyNoInteractions(sms, wechat);
    }

    private NotificationDeliveryWorker worker() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sms", sms);
        beans.addBean("wechat", wechat);
        return new NotificationDeliveryWorker(jobs, queue, beans.getBeanProvider(MiniNotificationSmsPort.class),
                beans.getBeanProvider(WechatSubscriptionPort.class), channels);
    }

    @Test
    void missingCountsReportZeroAndBothQueueTypesAreIncluded() {
        var db = mock(JdbcTemplate.class);
        when(db.queryForObject(anyString(), eq(Double.class), eq(NotificationDeliveryQueue.KIND),
                eq(NotificationDeliveryQueue.WECHAT_KIND))).thenReturn(null, 7.0);
        var metrics = new NotificationDeliveryMetrics(db);
        var registry = new SimpleMeterRegistry();
        try {
            metrics.bindTo(registry);
            var gauge = registry.get("fams.notification.pending").gauge();
            assertThat(gauge.value()).isZero();
            assertThat(gauge.value()).isEqualTo(7.0);
        } finally {
            registry.close();
        }
    }
}
