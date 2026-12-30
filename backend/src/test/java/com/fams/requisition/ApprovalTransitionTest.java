package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetHandoverPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ApprovalTransitionTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionReadRepository reads = mock(RequisitionReadRepository.class);
    private final RequisitionWorkflowRepository workflow = mock(RequisitionWorkflowRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current =
            new RequisitionActorContext.Current(1, "admin", 2, 3, Set.of(Role.ASSET_ADMIN));
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private final ObjectMapper json = new ObjectMapper();
    private final RequisitionService service = new RequisitionService(db, reads, workflow, json, clock, actors, null);

    @BeforeEach
    void administrator() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(reads.isVisible(current, 2)).thenReturn(true);
    }

    @Test
    void rejectInvalidDecisionsAndAlreadyProcessedApplications() {
        var header = mock(RequisitionWorkflowRepository.Header.class);
        when(workflow.lockHeader(2)).thenReturn(header);
        when(header.requestStatus()).thenReturn("APPROVED");
        assertThatThrownBy(() -> decide("APPROVED", null)).hasMessage("REQUISITION_ALREADY_DECIDED");
        when(header.requestStatus()).thenReturn("PENDING_ADMIN_DECISION");
        assertThatThrownBy(() -> decide("OTHER", "说明")).hasMessage("REQUISITION_DECISION_INVALID");
        assertThatThrownBy(() -> decide("REJECTED", " ")).hasMessage("REQUISITION_DECISION_INVALID");
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void decisionReplayRequiresCurrentVisibilityAndDoesNotLockHeader() {
        var input = new RequisitionInput.Decision("APPROVED", null);
        String hash = ReflectionTestUtils.invokeMethod(service, "digest", "decide:2:0", input);
        var prior = new RequisitionWorkflowRepository.Replay(4, 2, hash,
                "{\"id\":\"2\",\"requestVersion\":1,\"version\":2,\"requestStatus\":\"APPROVED\"}");
        when(workflow.lockReplay(1, "requisition:decide", "key")).thenReturn(prior);
        when(db.queryForObject(contains("SELECT expires_at"), eq(Timestamp.class), eq(4L)))
                .thenReturn(Timestamp.from(Instant.EPOCH.plusSeconds(1)));
        assertThat(decide("APPROVED", null).id()).isEqualTo("2");
        when(reads.isVisible(current, 2)).thenReturn(false);
        assertThatThrownBy(() -> decide("APPROVED", null)).hasMessage("REQUISITION_UNAVAILABLE");
        verify(workflow, never()).lockHeader(2);
    }

    private RequisitionViews.Detail decide(String decision, String reason) {
        return service.decide(actor, 2, 0, "key", new RequisitionInput.Decision(decision, reason));
    }

    @Test
    void targetChangeNeedsApprovalEligibleItemNoRecoveryAndExistingOwner() {
        var repository = mock(RequisitionHandoverRepository.class);
        var handovers = new RequisitionHandoverService(db, repository, json, clock, actors,
                null, mock(AssetHandoverPort.class), service, null);
        var header = mock(RequisitionHandoverRepository.Header.class);
        when(repository.lockHeader(2)).thenReturn(header);
        Runnable context = () -> handovers.targetChangeContext(actor, 2, 3);
        when(header.requestStatus()).thenReturn("CLOSED");
        assertThatThrownBy(context::run).hasMessage("REQUISITION_NOT_APPROVED");
        when(header.requestStatus()).thenReturn("WAITING_HANDOVER");
        assertThatThrownBy(context::run).hasMessage("REQUISITION_NOT_APPROVED");
        when(repository.hasApprovedDecision(2, 0)).thenReturn(true);
        var item = new RequisitionHandoverRepository.Allocation(3, 2, 4, 5, 6, 7, "WAITING_DELIVERY", 1, "{}", null);
        when(repository.lockAllocation(2, 3)).thenReturn(item);
        when(db.queryForList(contains("FROM fams_todo"), eq(Long.class), eq(3L)))
                .thenReturn(List.of(4L)).thenReturn(List.of());
        assertThatThrownBy(context::run).hasMessage("TARGET_CHANGE_PHYSICAL_STAGE_INVALID");
        when(repository.lockAssetLink(7)).thenReturn(
                new RequisitionHandoverRepository.BusinessLock(5, 2, 4, "REQUISITION", 1, null));
        assertThatThrownBy(context::run).hasMessage("REQUISITION_ALREADY_FINISHED");
    }
}
