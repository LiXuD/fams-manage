package com.fams.reminder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.RequisitionActorContext.Actor;
import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;

class FollowupReplayBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final Actor actor = new Actor(7, 1, 1, NOW.plusSeconds(60), null, UUID.randomUUID());
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final UUID key = UUID.randomUUID();

    private ReminderFollowupService service() {
        var actors = mock(RequisitionActorContext.class);
        when(actors.revalidateLocked(actor)).thenReturn(new Current(7, "admin", 8, 9, Set.of(Role.ASSET_ADMIN)));
        return new ReminderFollowupService(db, actors, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @CsvSource({"21,60", "20,61"})
    void sameKeyCannotChangeReminderOrNextContact(long id, int seconds) {
        var existing = new ReminderFollowupService.Followup("1", "20", "ok", NOW.plusSeconds(60), NOW, "7");
        when(db.query(contains("f.request_key=?"), ArgumentMatchers.<RowMapper<ReminderFollowupService.Followup>>any(),
                eq(7L), eq(key.toString()))).thenReturn(List.of(existing));
        var input = new ReminderFollowupService.Input(" ok ", NOW.plusSeconds(seconds));
        var followups = service();
        assertThatThrownBy(() -> followups.record(actor, id, key, input))
                .isInstanceOf(ReminderFailure.class).hasMessage("REMINDER_FOLLOWUP_KEY_CONFLICT");
    }

    @Test
    void missingSubjectCannotBeViewed() {
        var followups = service();
        assertThatThrownBy(() -> followups.get(actor, 20))
                .isInstanceOf(ReminderFailure.class).hasMessage("REMINDER_FOLLOWUP_NOT_AVAILABLE");
    }

    @ParameterizedTest
    @CsvSource({"INBOUND,fams_inbound_receipt", "TRANSFER_ITEM,fams_transfer_item",
            "REQUISITION_ALLOCATION,fams_requisition_allocation"})
    void lockBusinessRowBeforeCheckingCurrentStage(String type, String table) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString(1)).thenReturn(type);
        when(row.getLong(2)).thenReturn(45L);
        when(db.query(contains("SELECT r.business_type"), ArgumentMatchers.<RowMapper<Object>>any(), eq(20L)))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
        var input = new ReminderFollowupService.Input("ok", NOW.plusSeconds(60));
        var followups = service();
        assertThatThrownBy(() -> followups.record(actor, 20, key, input))
                .isInstanceOf(ReminderFailure.class).hasMessage("REMINDER_FOLLOWUP_STAGE_CHANGED");
        verify(db).queryForList("SELECT id FROM " + table + " WHERE id=? FOR UPDATE", Long.class, 45L);
    }
}
