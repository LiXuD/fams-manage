package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ReminderInputBoundaryTest {
    @Test
    void absentTimeIsNotReplacedWithCurrentTime() {
        var reminders = new BusinessReminderService(null, null, new ObjectMapper(), Clock.systemUTC());
        Instant missing = ReflectionTestUtils.invokeMethod(reminders, "instant", (Object) null);
        Instant escalation = ReflectionTestUtils.invokeMethod(DutyEscalationService.class, "instant", (Object) null);
        assertThat(missing).isNull();
        assertThat(escalation).isNull();
    }

    @Test
    void unsupportedSubjectCannotSelectTable() throws Exception {
        var db = mock(JdbcTemplate.class);
        var followups = new ReminderFollowupService(db, null, Clock.systemUTC());
        var constructor = Class.forName(ReminderFollowupService.class.getName() + "$Subject")
                .getDeclaredConstructor(String.class, long.class, String.class, Timestamp.class);
        constructor.setAccessible(true);
        var subject = constructor.newInstance("UNKNOWN", 1L, "OPEN", Timestamp.from(Instant.EPOCH));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(followups, "lockSubject", subject))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(db);
    }
}
