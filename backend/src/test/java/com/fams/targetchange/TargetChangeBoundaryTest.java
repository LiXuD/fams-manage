package com.fams.targetchange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class TargetChangeBoundaryTest {
    private final TargetChangeRepository repository = mock(TargetChangeRepository.class);
    private final TargetChangePort port = mock(TargetChangePort.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final ObjectMapper json = new ObjectMapper();
    private TargetChangeWorkflow workflow;

    @BeforeEach
    void configure() {
        when(port.businessType()).thenReturn("REPAIR");
        when(actors.revalidateLocked(actor)).thenReturn(current);
        workflow = new TargetChangeWorkflow(repository, json, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
                actors, List.of(port));
    }

    @Test
    void unknownBusinessDoesNotResolveToAnotherAdapter() {
        assertThatThrownBy(() -> workflow.context(actor, "OTHER", 1, 2))
                .isInstanceOf(TargetChangeFailure.class).hasMessage("TARGET_CHANGE_BUSINESS_INVALID");
    }

    @Test
    void expiredReceiptDoesNotHideChangedProposal() {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var proposal = mock(TargetChangeRepository.ChangeRow.class);
        when(proposal.businessType()).thenReturn("REPAIR");
        when(proposal.status()).thenReturn("REJECTED");
        when(repository.find(1, false)).thenReturn(proposal);
        when(repository.find(1, true)).thenReturn(proposal);
        when(repository.lockReceipt(any())).thenReturn(new TargetChangeRepository.Receipt(4, "old", "{}"));
        when(repository.receiptExpiry(4)).thenReturn(Instant.EPOCH);
        var decision = new TargetChangeInput.Decision("APPROVED", "核准");
        assertThatThrownBy(() -> workflow.decide(actor, "REPAIR", 1, 0, "key", decision))
                .isInstanceOf(TargetChangeFailure.class).hasMessage("TARGET_CHANGE_VERSION_CONFLICT");
        verify(repository).deleteReceipt(4);
        verify(repository, never()).saveReceipt(any());
    }

    @Test
    void versionAndSnapshotAreIndependentPreconditions() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        var target = json.createObjectNode().put("employeeId", 3);
        when(port.canonicalTarget(target)).thenReturn(target);
        var context = new TargetChangeViews.RepairContext("REPAIR", "1", "2", 1, 1, "3",
                1, "A01", null, null, null, null, 1L);
        assertThat(context.target()).isNull();
        when(port.context(actor, 1, 2)).thenReturn(context);
        var input = new TargetChangeInput.Proposal(1, 2, Map.of(), target, "变更", "A01", "实物已核对", true);
        for (long version : new long[] {0, 1}) {
            assertThatThrownBy(() -> workflow.propose(actor, "REPAIR", version, "key", input))
                    .isInstanceOf(TargetChangeFailure.class).hasMessage("TARGET_CHANGE_SCOPE_CHANGED");
        }
        verify(repository, never()).saveReceipt(any());
    }

    @Test
    void handoverKeepsOnlyPublicTimestampsAndDestination() {
        var values = new LinkedHashMap<String, Object>();
        values.put("id", 1L);
        values.put("asset_id", 2L);
        values.put("target_json", "{}");
        values.put("delivered_at", LocalDateTime.of(2026, 1, 1, 0, 0));
        values.put("receipt_deadline_at", null);
        values.put("destination_text", "一号库");
        var handover = TargetChangeViews.handover(json, values);
        assertThat(handover.deliveredAt()).isEqualTo("2026-01-01T00:00:00Z");
        assertThat(handover.receiptDeadlineAt()).isNull();
        assertThat(handover.destinationText()).isEqualTo("一号库");
        var empty = new TargetChangeViews.TargetDisplay(null, null, null);
        Object wire = ReflectionTestUtils.invokeMethod(empty, "toWire");
        assertThat(wire).isNull();
    }
}
