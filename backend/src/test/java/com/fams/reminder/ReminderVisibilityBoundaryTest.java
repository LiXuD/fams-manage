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
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ReminderVisibilityBoundaryTest {
    private final Actor actor = new Actor(7, 1, 1, null, null, UUID.randomUUID());
    private final JdbcTemplate db = mock(JdbcTemplate.class);

    private MessageService service(Role... roles) {
        var actors = mock(RequisitionActorContext.class);
        when(actors.revalidateRepairParticipantLocked(actor))
                .thenReturn(new Current(7, "reader", 8, 9, Set.of(roles)));
        return new MessageService(db, mock(MessageReadRepository.class), actors, Clock.systemUTC());
    }

    @Test
    void adminWhoAlsoAssistsRepairsCanOnlyReadOwnInvitations() {
        var messages = service(Role.ASSET_ADMIN, Role.TECH_ASSISTANT);
        assertThatThrownBy(() -> messages.read(actor, "TODO", 42)).hasMessage("MESSAGE_NOT_AVAILABLE");
        verify(db).queryForList(contains("t.business_type<>'REPAIR_TECH' OR t.assignee_account_id=?"),
                eq(Long.class), eq(42L), eq(7L));
    }

    @Test
    void departmentManagerWithAssistantRoleDoesNotInheritEmployeePool() {
        var messages = service(Role.DEPARTMENT_ASSET_MANAGER, Role.TECH_ASSISTANT);
        assertThatThrownBy(() -> messages.read(actor, "REMINDER", 42)).hasMessage("MESSAGE_NOT_AVAILABLE");
        verify(db).queryForList(contains("r.recipient_pool_type"), eq(Long.class), eq(42L), eq(7L), eq("_NONE_"));
    }

    @Test
    void unknownKindIsRejectedBeforeReceiptLookup() {
        var messages = service(Role.EMPLOYEE);
        assertThatThrownBy(() -> messages.read(actor, "UNKNOWN", 42))
                .isInstanceOf(ReminderFailure.class).hasMessage("MESSAGE_KIND_INVALID");
        org.mockito.Mockito.verifyNoInteractions(db);
    }
}
