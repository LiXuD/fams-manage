package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class DutyAssignmentContractTest {
    private static final String POOL = "WAREHOUSE_OPERATOR";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final DutyRepository repository = mock(DutyRepository.class);
    private final DutyService service = new DutyService(db, repository, new ObjectMapper(), Clock.systemUTC());

    @Test
    void invalidAssignmentsCannotLockDutyRows() {
        reject("OTHER", 2, 3L);
        reject(POOL, 0, 3L);
        reject(POOL, 2, 2L);
        verifyNoInteractions(db, repository);
    }

    private void reject(String pool, long primary, Long backup) {
        assertThatThrownBy(() -> service.replace(1, UUID.randomUUID(), pool, primary, backup, 0, "key"))
                .hasMessage("DUTY_ASSIGNMENT_INVALID");
    }

    @Test
    void missingAssignmentIsOmittedAndLostVersionRaceCannotInsertSuccessor() {
        assertThat(service.current(1).items()).isEmpty();
        when(repository.lockActive(POOL)).thenReturn(new DutyRepository.LockedAssignment(3, 2));
        when(repository.isMember(POOL, 4)).thenReturn(true);
        assertThatThrownBy(() -> service.replace(1, UUID.randomUUID(), POOL, 4, null, 2, "key"))
                .hasMessage("DUTY_VERSION_CONFLICT");
        verify(db, never()).update(startsWith(" INSERT INTO fams_duty_assignment"), any(Object[].class));
    }

    @Test
    void escalationUsesEligiblePrimaryThenBackupThenAllEffectiveMembers() {
        var reads = mock(ReminderScanRepository.class);
        var escalation = new DutyEscalationService(db, reads, new ObjectMapper(), Clock.systemUTC());
        var all = List.of(1L, 2L);
        when(db.queryForList(anyString(), eq(Long.class), eq(POOL))).thenReturn(all);
        when(reads.activeDutyContacts(POOL)).thenReturn(null,
                new ReminderScanRepository.DutyContacts(1, 2L),
                new ReminderScanRepository.DutyContacts(3, 2L),
                new ReminderScanRepository.DutyContacts(3, null),
                new ReminderScanRepository.DutyContacts(3, 0L),
                new ReminderScanRepository.DutyContacts(3, 9L));
        for (var expected : List.of(all, List.of(1L), List.of(2L), all, all, all)) {
            List<Long> targets = ReflectionTestUtils.invokeMethod(escalation, "targets", POOL);
            assertThat(targets).isEqualTo(expected);
        }
    }

    @Test
    void historicalSnapshotWithoutTimezoneEscalatesAtShanghaiMidnight() {
        var reads = mock(ReminderScanRepository.class);
        var midnight = Instant.parse("2026-01-01T16:00:00Z");
        var due = LocalDateTime.of(2026, 1, 1, 15, 0);
        var snapshot = """
                {"notificationEscalationThresholds":{"firstExecutionOverdueNaturalDays":1}}
                """;
        var notice = new ReminderScanRepository.EscalationNotice(5, 8, due, due, snapshot);
        when(reads.escalationPage(contains("r.stage='FIRST_EXECUTION'"), eq(0L))).thenReturn(List.of(notice));
        when(db.queryForList(anyString(), eq(Long.class), eq(POOL))).thenReturn(List.of(7L));

        new DutyEscalationService(db, reads, new ObjectMapper(),
                Clock.fixed(midnight.minusMillis(1), ZoneOffset.UTC)).escalate();
        verify(db, never()).update(anyString(), any(Object[].class));
        new DutyEscalationService(db, reads, new ObjectMapper(), Clock.fixed(midnight, ZoneOffset.UTC)).escalate();
        var day = LocalDate.of(2026, 1, 2);
        verify(db).update(contains("INSERT INTO fams_business_reminder"), eq("INBOUND"), eq(8L),
                eq("FIRST_EXECUTION"), eq(Timestamp.from(due.toInstant(ZoneOffset.UTC))), eq(day), eq(day),
                eq("DUTY_UNREAD_ESCALATION"), eq(POOL), eq(7L), eq(Timestamp.from(midnight)));
    }

    @Test
    void rejectionReturnsExistingCorrelationIdOrGeneratesOne() {
        var request = new MockHttpServletRequest();
        var controller = new DutyController(service, null, request);
        var conflict = new ReminderFailure(409, "DUTY_VERSION_CONFLICT");
        assertThat(controller.rejection(conflict, request).getBody().getRequestId()).isNotNull();
        UUID id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        assertThat(controller.rejection(conflict, request).getBody().getRequestId()).isEqualTo(id);
    }
}
