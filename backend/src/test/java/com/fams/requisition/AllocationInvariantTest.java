package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AllocationInvariantTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionWorkflowRepository workflow = mock(RequisitionWorkflowRepository.class);
    private final RequisitionService service = new RequisitionService(db, null, workflow, new ObjectMapper(),
            Clock.systemUTC(), null, null);
    private final RequisitionWorkflowRepository.DemandRow row = mock(RequisitionWorkflowRepository.DemandRow.class);
    private final RequisitionInput.Allocation allocation = new RequisitionInput.Allocation(ref(1), 5L, "替换旧卡");
    private final RequisitionWorkflowRepository.Predecessor old =
            new RequisitionWorkflowRepository.Predecessor(2, 3, "WAITING_DELIVERY");

    @ParameterizedTest
    @CsvSource({"0,1,ACTIVE,IN_STOCK,NORMAL", "1,9,ACTIVE,IN_STOCK,NORMAL", "1,1,DRAFT,IN_STOCK,NORMAL",
            "1,1,ACTIVE,IN_USE,NORMAL", "1,1,ACTIVE,IN_STOCK,LOST"})
    void allocationRequiresExactVersionCategoryAndAvailability(long version, long category,
            String stage, String lifecycle, String exception) {
        when(row.categoryId()).thenReturn(1L);
        assertUnavailable();
        var asset = new RequisitionWorkflowRepository.Asset(1, version, category, null, "A", "设备", "M",
                stage, lifecycle, exception);
        when(workflow.lockAsset(1)).thenReturn(asset);
        assertUnavailable();
        verifyNoInteractions(db);
    }

    private void assertUnavailable() {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "lockAllocationAsset", allocation, old, row))
                .isInstanceOf(RequisitionFailure.class).hasMessage("REQUISITION_ASSET_UNAVAILABLE");
    }

    @ParameterizedTest
    @CsvSource({"true,REQUISITION,1,2", "false,OTHER,1,2", "false,REQUISITION,9,2", "false,REQUISITION,1,9"})
    void replacementCannotReleaseAStaleOrForeignLock(boolean released, String business, long request, long demand) {
        rejectLock();
        var lock = new RequisitionWorkflowRepository.AssetLock(
                released ? LocalDateTime.of(2026, 1, 1, 0, 0) : null, business, request, demand);
        when(workflow.lockAssetLink(3)).thenReturn(lock);
        rejectLock();
        verifyNoInteractions(db);
    }

    private void rejectLock() {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "replacePredecessor",
                old, 1L, 2L, allocation)).hasMessage("REQUISITION_LOCK_CONFLICT");
    }

    @Test
    void predecessorMustStillAwaitDeliveryAndReplacementNeedsReason() {
        rejectPredecessor(allocation);
        when(workflow.lockPredecessor(5, 1, 2)).thenReturn(
                new RequisitionWorkflowRepository.Predecessor(2, 3, "CANCELLED"));
        rejectPredecessor(allocation);
        when(workflow.lockPredecessor(5, 1, 2)).thenReturn(old);
        rejectPredecessor(new RequisitionInput.Allocation(ref(1), 5L, " "));
    }

    private void rejectPredecessor(RequisitionInput.Allocation input) {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "lockPredecessor", input, 1L, 2L, row))
                .hasMessage("REQUISITION_REPLACEMENT_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"0,spec,purpose,true,PERSONAL", "10001,spec,purpose,true,PERSONAL", "1,' ',purpose,true,PERSONAL",
            "1,spec,' ',true,PERSONAL", "1,spec,purpose,false,PERSONAL", "1,spec,purpose,true,UNKNOWN",
            "1,spec,purpose,true,SHARED"})
    void borrowingRequiresPersonalDemand(int quantity, String spec, String purpose, boolean dated, String custody) {
        var demand = new RequisitionInput.Demand(ref(1), spec, null, null, purpose, dated ? LocalDate.EPOCH : null,
                custody, ref(2), ref(3), ref(4), quantity);
        var draft = new RequisitionInput.Draft(java.util.List.of(demand), "BORROW", LocalDate.EPOCH.plusDays(1));
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "validateDemand", demand, draft))
                .hasMessage("REQUISITION_DEMAND_INVALID");
    }

    private RequisitionInput.Reference ref(long id) {
        return new RequisitionInput.Reference(id, 1);
    }
}
