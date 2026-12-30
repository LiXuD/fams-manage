package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.inbound.InventoryInboundPort;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class InventoryDecisionBranchTest {
    private final InventoryInboundPort inbounds = mock(InventoryInboundPort.class);
    private final InventoryFindingRepository findings = mock(InventoryFindingRepository.class);
    private final InventoryFindingService finding = new InventoryFindingService(null, null, null, null,
            findings, new ObjectMapper(), null, null, null, inbounds, Clock.systemUTC());
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);

    @ParameterizedTest
    @CsvSource({",2,3", "1,,3", "1,2,"})
    void incompleteInboundLinkCannotReadOrReserveTarget(Long asset, Long receipt, Long version) {
        var input = new InventoryFindingInput.Decision(0, "LINK_INBOUND", asset, receipt, version, "核对入库", "入库验收记录");
        assertThatThrownBy(() -> resolve(input)).isInstanceOf(InventoryFailure.class)
                .hasMessage("INVENTORY_FINDING_TARGET_INVALID");
        verifyNoInteractions(inbounds, findings);
    }

    @ParameterizedTest
    @CsvSource({"false,,INVENTORY_FINDING_OWNER_CHANGED", "true,ACCEPTED,INVENTORY_FINDING_ALREADY_LINKED",
            "false,CANCELLED,INVENTORY_FINDING_OWNER_CHANGED"})
    void rejectMissingCancelledOrAlreadyLinkedReceipt(boolean linked, String status, String code) {
        if (status != null) {
            when(inbounds.context(actor, 2, 1)).thenReturn(
                    new InventoryInboundPort.Context("2", 3, status, "1", "A01", 7, "ACTIVE", "ACCEPTED", true));
        }
        when(findings.hasLockedLinkForAnotherObservation(1, 4)).thenReturn(linked);
        assertThatThrownBy(() -> resolve(link())).isInstanceOf(InventoryFailure.class).hasMessage(code);
    }

    @ParameterizedTest
    @CsvSource({"PENDING,ACTIVE,PROCESSING", "ACCEPTED,DRAFT,PROCESSING", "ACCEPTED,ACTIVE,CLOSED"})
    void closeOnlyAfterReceiptItemAndCardAreAllEffective(String item, String card, String expected) {
        when(inbounds.context(actor, 2, 1)).thenReturn(
                new InventoryInboundPort.Context("2", 3, "ACCEPTED", "1", "A01", 7, card, item, true));
        assertThat(resolve(link())).extracting("status", "kind", "assetVersion")
                .containsExactly(expected, "FORMAL_INBOUND", 7L);
    }

    @Test
    void changedInboundVersionRequiresRefresh() {
        when(inbounds.context(actor, 2, 1)).thenReturn(
                new InventoryInboundPort.Context("2", 4, "ACCEPTED", "1", "A01", 7, "ACTIVE", "ACCEPTED", true));
        assertThatThrownBy(() -> resolve(link())).isInstanceOf(InventoryFailure.class)
                .hasMessage("INVENTORY_FINDING_OWNER_CHANGED");
        verifyNoInteractions(findings);
    }

    private InventoryFindingInput.Decision link() {
        return new InventoryFindingInput.Decision(0, "LINK_INBOUND", 1L, 2L, 3L, "核对入库", "已复核入库单和资产卡片");
    }

    private Object resolve(InventoryFindingInput.Decision input) {
        return ReflectionTestUtils.invokeMethod(finding, "resolveInbound", input, null, actor, 4L);
    }

    @ParameterizedTest
    @CsvSource({"NOTE,true,false,INVENTORY_LATE_UNEXPECTED_RECHECK",
            "NOTE,false,true,INVENTORY_LATE_RECHECK_REQUIRED",
            "CONFIRM_RECHECK,true,true,INVENTORY_LATE_UNEXPECTED_RECHECK",
            "CONFIRM_RECHECK,false,false,INVENTORY_LATE_FOLLOWUP_REQUIRED",
            "CONFIRM_RECHECK,false,true,INVENTORY_LATE_FOLLOWUP_REQUIRED",
            "OTHER,false,false,INVENTORY_LATE_DECISION_INVALID"})
    void lateCaseCannotBypassRecheck(String method, boolean draft, boolean open, String expected) {
        var inventory = mock(InventoryService.class);
        var service = new InventoryLateService(mock(JdbcTemplate.class), null, null, new ObjectMapper(),
                null, null, inventory, Clock.systemUTC());
        var input = mock(InventoryLateInput.class);
        when(input.method()).thenReturn(method);
        if (draft) {
            var recheck = mock(InventoryInput.Draft.class);
            when(input.recheck()).thenReturn(recheck);
        }
        var previous = mock(InventoryLateRepository.Decision.class);
        when(previous.result()).thenReturn("FOLLOWUP_OPEN");
        when(previous.linkedTaskId()).thenReturn(null);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "resolveLateCase",
                open ? previous : null, input, null, actor, null, 4L, UUID.randomUUID()))
                .isInstanceOf(InventoryFailure.class).hasMessage(expected);
        verifyNoInteractions(inventory);
    }

    @ParameterizedTest
    @CsvSource({"259201,1,TIME_REVIEW", "259200,1,VALID", "10,13,TIME_REVIEW",
            "10,12,VALID", "10,-3,TIME_REVIEW", "10,-2,VALID"})
    void retentionAndClockToleranceIncludeTheirExactBoundary(long elapsed, long observed, String decision) {
        var input = mock(InventoryObservationInput.Observation.class);
        var anchor = Instant.EPOCH;
        var persisted = anchor.plusSeconds(elapsed);
        when(input.rawScannedAt()).thenReturn(null);
        when(input.rawObservedAt()).thenReturn(anchor.plusSeconds(observed));
        when(input.firstPersistedAt()).thenReturn(persisted);
        when(input.expiresAt()).thenReturn(persisted.plusSeconds(72 * 3600));
        var result = InventoryObservationTime.evaluate(input, anchor, anchor, persisted);
        assertThat(result).isEqualTo(new InventoryObservationTime.Result(decision, anchor.plusSeconds(observed), persisted));
    }
}
