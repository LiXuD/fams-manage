package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.ObjectMapper;

class NoticeRoleSelectionTest {
    private final BusinessResultNoticeRepository repository = mock(BusinessResultNoticeRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final BusinessResultNoticeService service = new BusinessResultNoticeService(
            repository, actors, new ObjectMapper(), Clock.systemUTC());

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"EMPLOYEE", "DEPARTMENT_ASSET_MANAGER", "WAREHOUSE_OPERATOR", "ASSET_ADMIN"})
    void auditUsesActualObjectionRole(Role role) {
        var id = UUID.randomUUID();
        when(actor.requestId()).thenReturn(id);
        when(actors.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(1, "reader", 2, 3, Set.of(role)));
        var target = new BusinessResultNoticeRepository.ObjectionTarget(5, "REPAIR", 6);
        when(repository.lockObjectionTarget(4, 2)).thenReturn(target);
        service.objection(actor, 4, "key", "需要复核");
        verify(repository).openReview(eq(target), any());
        verify(repository).insertObjectionAudit(eq(id), eq(1L), eq(role.name()), eq(4L), any(), anyString());
    }

    @Test
    void inaccessibleNoticeCannotOpenObjectionOrBeMarkedRead() {
        when(actors.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(
                1, "reader", 2, 3, Set.of(Role.EMPLOYEE)));
        assertThatThrownBy(() -> service.objection(actor, 4, "key", "申请复核")).hasMessage("REQUISITION_UNAVAILABLE");
        assertThatThrownBy(() -> service.read(actor, 4)).hasMessage("REQUISITION_UNAVAILABLE");
        verify(repository, never()).openReview(any(), any());
    }
}
