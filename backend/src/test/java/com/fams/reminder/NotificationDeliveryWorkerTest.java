package com.fams.reminder;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.MiniNotificationSmsPort;
import com.fams.job.DurableJobService;
import com.fams.masterdata.NotificationChannelConfigPort;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class NotificationDeliveryWorkerTest {

    @Test
    void disablingSmsDuringDeliveryStopsClaimingUntilEnabledAgain() {
        var jobs = mock(DurableJobService.class);
        var queue = mock(NotificationDeliveryQueue.class);
        var adapters = new StaticListableBeanFactory();
        var active = new NotificationChannelConfigPort.Templates("reminder-test", "");
        var templates = new AtomicReference<>(active);
        var claim = new DurableJobService.Claim(UUID.randomUUID(), NotificationDeliveryQueue.KIND,
                "reminder:1", 1L, "worker", 1, 1, Instant.EPOCH.plusSeconds(120));
        var lease = Duration.ofMinutes(2);
        when(jobs.claim(eq(NotificationDeliveryQueue.KIND), anyString(), eq(lease)))
                .thenReturn(Optional.of(claim)).thenReturn(Optional.empty());
        when(queue.eligibleTemplate(claim)).thenReturn(active.smsTemplate());
        adapters.addBean("sms", (MiniNotificationSmsPort) (recipient, template, deliveryKey) -> {
            templates.set(NotificationChannelConfigPort.Templates.unconfigured());
            return MiniNotificationSmsPort.Result.ACCEPTED;
        });
        var worker = new NotificationDeliveryWorker(jobs, queue,
                adapters.getBeanProvider(MiniNotificationSmsPort.class),
                adapters.getBeanProvider(WechatSubscriptionPort.class), templates::get);

        worker.poll();
        verify(jobs, times(1)).claim(eq(NotificationDeliveryQueue.KIND), anyString(), eq(lease));

        templates.set(active);
        worker.poll();
        verify(jobs, times(2)).claim(eq(NotificationDeliveryQueue.KIND), anyString(), eq(lease));
    }
}
