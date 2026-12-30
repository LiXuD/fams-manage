package com.fams.reminder;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.MiniNotificationSmsPort;
import com.fams.job.DurableJobService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class NotificationDispatchPolicyTest {
    private final DurableJobService jobs = mock(DurableJobService.class);
    private final NotificationDeliveryQueue queue = mock(NotificationDeliveryQueue.class);
    private final NotificationDeliveryWorker worker = new NotificationDeliveryWorker(jobs, queue, null, null, null);
    private final MiniNotificationSmsPort sms = mock(MiniNotificationSmsPort.class);
    private final WechatSubscriptionPort wechat = mock(WechatSubscriptionPort.class);
    private final UUID id = UUID.randomUUID();

    @Test
    void ineligibleRecipientNeverReachesEitherProvider() {
        var smsClaim = claim(1, "SMS");
        var wechatClaim = claim(1, "WECHAT");
        ReflectionTestUtils.invokeMethod(worker, "send", sms, smsClaim);
        ReflectionTestUtils.invokeMethod(worker, "sendWechat", wechat, wechatClaim);
        verify(jobs).fail(smsClaim, "RECIPIENT_UNAVAILABLE_OR_READ", false);
        verify(jobs).fail(wechatClaim, "RECIPIENT_UNAVAILABLE_OR_READ", false);
        verifyNoInteractions(sms, wechat);
    }

    @ParameterizedTest
    @CsvSource({"REJECTED,1,SMS_REJECTED,false", "RETRYABLE,4,SMS_RETRYABLE,true",
            "RETRYABLE,5,SMS_RETRYABLE,false", "UNKNOWN,1,SMS_RESULT_UNKNOWN,true"})
    void smsStopsAfterFifthAttemptOrPermanentRejection(MiniNotificationSmsPort.Result result,
            int attempts, String code, boolean retryable) {
        var claim = claim(attempts, "SMS");
        when(queue.eligibleTemplate(claim)).thenReturn("template");
        when(sms.sendReminder(1, "template", id.toString())).thenReturn(result);
        ReflectionTestUtils.invokeMethod(worker, "send", sms, claim);
        verify(jobs).fail(claim, code, retryable);
        verify(jobs, never()).complete(any(), anyString(), any());
    }

    @ParameterizedTest
    @CsvSource({"false,,", "true,,3", "true,2,", "true,2,3"})
    void missingContextBindingOrConsumedGrantMustStopDelivery(boolean found, Long grant, Long binding) {
        var claim = claim(1, "WECHAT");
        when(queue.eligibleWechatTemplate(claim)).thenReturn("template");
        if (found) {
            when(queue.wechatContext(claim)).thenReturn(context(grant));
        }
        when(queue.activeBinding(1)).thenReturn(binding);
        ReflectionTestUtils.invokeMethod(worker, "sendWechat", wechat, claim);
        verify(jobs).fail(claim, "GRANT_UNAVAILABLE", false);
        verifyNoInteractions(wechat);
    }

    @ParameterizedTest
    @CsvSource({"REJECTED,1,WECHAT_REJECTED,false", "RETRYABLE,4,WECHAT_RETRYABLE,true",
            "RETRYABLE,5,WECHAT_RETRYABLE,false", "UNKNOWN,5,WECHAT_RESULT_UNKNOWN,false"})
    void wechatFailureCannotAcknowledgeDelivery(WechatSubscriptionPort.Result result, int attempts,
            String code, boolean retryable) {
        var claim = claim(attempts, "WECHAT");
        when(queue.eligibleWechatTemplate(claim)).thenReturn("template");
        when(queue.wechatContext(claim)).thenReturn(context(2L));
        when(queue.activeBinding(1)).thenReturn(3L);
        when(queue.consumeGrant(2L, id.toString())).thenReturn(true);
        when(wechat.send(any())).thenReturn(result);
        ReflectionTestUtils.invokeMethod(worker, "sendWechat", wechat, claim);
        verify(wechat).send(any());
        verify(jobs).fail(claim, code, retryable);
        verify(jobs, never()).complete(eq(claim), anyString(), any());
    }

    private DurableJobService.Claim claim(int attempts, String kind) {
        return new DurableJobService.Claim(id, kind, "1", 1, "worker", 1, attempts, Instant.MAX);
    }

    private NotificationDeliveryQueue.WechatContext context(Long grant) {
        return new NotificationDeliveryQueue.WechatContext(grant, 1, "LOAN", 4, Timestamp.from(Instant.EPOCH));
    }
}
