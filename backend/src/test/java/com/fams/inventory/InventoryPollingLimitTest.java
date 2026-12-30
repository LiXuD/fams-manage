package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class InventoryPollingLimitTest {
    @Test
    void backlogIsBoundedToFiftyStartsPerPoll() {
        var service = mock(InventoryService.class);
        when(service.startDue()).thenReturn(true);
        new InventorySchedule(service).run();
        verify(service, times(50)).startDue();
    }

    @Test
    void nextPollCanResumeAfterFailureAndStopWhenEmpty() {
        var service = mock(InventoryService.class);
        when(service.startDue()).thenThrow(new IllegalStateException("busy")).thenReturn(true, false);
        var schedule = new InventorySchedule(service);
        schedule.run();
        schedule.run();
        verify(service, times(3)).startDue();
    }

    @Test
    void invalidCleanupLimitCannotOpenTransactionOrTouchAttachments() {
        var db = mock(JdbcTemplate.class);
        var evidence = mock(AttachmentEvidencePort.class);
        var transactions = mock(PlatformTransactionManager.class);
        var retention = new InventoryUploadRetention(db, evidence, Clock.systemUTC(), transactions);
        for (int invalid : new int[]{0, 101}) {
            assertThatThrownBy(() -> retention.expire(invalid)).isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(db, evidence, transactions);
    }
}
