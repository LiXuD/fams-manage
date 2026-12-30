package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class FirstExecutionDeadlineTest {
    private final ReassignmentReminderService reminders =
            new ReassignmentReminderService(null, null, Clock.systemUTC(), new ObjectMapper());

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"[]", "{\"workWeek\":0}", "{\"workWeek\":[]}", "{\"workWeek\":[\"OTHER\"]}",
            "{\"warehouseFirstExecutionDeadlineWorkdays\":0}", "{\"warehouseFirstExecutionDeadlineWorkdays\":31}"})
    void invalidFrozenCalendarDoesNotScheduleReminder(String snapshot) {
        assertThat(expired(snapshot, Instant.parse("2026-03-01T00:00:00Z"))).isFalse();
    }

    @Test
    void absentWorkWeekUsesWeekdaysAndExpiresAtMidnightAfterSecondWorkday() {
        // Friday acquisition in Asia/Shanghai. Monday and Tuesday are the two working days.
        Instant midnight = Instant.parse("2026-01-06T16:00:00Z");
        assertThat(expired("{}", midnight.minusMillis(1))).isFalse();
        assertThat(expired("{}", midnight)).isTrue();
    }

    private boolean expired(String snapshot, Instant time) {
        var claim = new ReminderScanRepository.FirstExecutionClaim("INBOUND", 1, 2,
                LocalDateTime.of(2026, 1, 2, 1, 0), snapshot);
        return Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(reminders, "firstExecutionExpired", claim, time));
    }
}
