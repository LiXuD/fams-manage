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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class HandoverLockContractTest {
    private static final LocalDateTime TIME = LocalDateTime.of(2026, 1, 1, 0, 0);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionHandoverRepository repository = mock(RequisitionHandoverRepository.class);
    private final RequisitionHandoverService service = new RequisitionHandoverService(db, repository,
            new ObjectMapper(), Clock.systemUTC(), null, null, null, null, null);
    private final RequisitionHandoverRepository.Allocation item = new RequisitionHandoverRepository.Allocation(
            1, 2, 3, 4, 5, 6, "WAITING_DELIVERY", 7, "{}", null);

    @Test
    void ownerDisappearingAfterCompletionIsAConflict() {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "processor", 2L))
                .isInstanceOf(RequisitionFailure.class).hasMessage("REQUISITION_ALREADY_FINISHED");
        when(repository.lockOwner(2)).thenReturn(new RequisitionHandoverRepository.Owner(8, 1));
        Long current = ReflectionTestUtils.invokeMethod(service, "processor", 2L);
        assertThat(current).isEqualTo(8);
    }

    @ParameterizedTest
    @CsvSource({",2,3,REQUISITION,1,false", "4,2,3,REQUISITION,1,true", "9,2,3,REQUISITION,1,false",
            "4,9,3,REQUISITION,1,false", "4,2,9,REQUISITION,1,false", "4,2,3,OTHER,1,false",
            "4,2,3,REQUISITION,2,false"})
    void lockMustIdentifySameLiveBusinessItem(Long asset, long request, long demand, String type,
            long version, boolean released) {
        if (asset != null) {
            when(repository.lockAssetLink(6)).thenReturn(new RequisitionHandoverRepository.BusinessLock(
                    asset, request, demand, type, version, released ? TIME : null));
        }
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "locked", item, 1L))
                .isInstanceOf(RequisitionFailure.class).hasMessage("HANDOVER_LOCK_CHANGED");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({",2,3,4,5,6,7,false", "1,2,3,4,5,6,7,true", "8,2,3,4,5,6,7,false",
            "1,8,3,4,5,6,7,false", "1,2,8,4,5,6,7,false", "1,2,3,8,5,6,7,false",
            "1,2,3,4,8,6,7,false", "1,2,3,4,5,8,7,false", "1,2,3,4,5,6,8,false"})
    void receiptMustBindTheSameIdentityAndVersions(Long allocation, long account, long employee,
            long epoch, long authVersion, long requestVersion, long version, boolean consumed) {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.id()).thenReturn(2L);
        when(current.employeeId()).thenReturn(3L);
        var actor = mock(RequisitionActorContext.Actor.class);
        when(actor.authEpoch()).thenReturn(4L);
        when(actor.authorizationVersion()).thenReturn(5L);
        var header = mock(RequisitionHandoverRepository.Header.class);
        when(header.requestVersion()).thenReturn(6L);
        if (allocation != null) {
            when(repository.lockGrant(anyString())).thenReturn(new RequisitionHandoverRepository.Grant(
                    allocation, account, employee, epoch, authVersion, requestVersion, version, consumed ? TIME : null));
        }
        var input = new HandoverInput.Receipt("a".repeat(43), "A01", true, "签收");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "verifyReceiptGrant",
                input, 1L, current, actor, header, item))
                .isInstanceOf(RequisitionFailure.class).hasMessage("HANDOVER_GRANT_INVALID");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"false,DELIVERED_WAITING_RECEIPT,REQUISITION_FORBIDDEN",
            "true,WAITING_DELIVERY,HANDOVER_NOT_DELIVERED",
            "true,DELIVERED_WAITING_RECEIPT,PROXY_RECEIPT_DISPUTED"})
    void proxyReviewNeedsAdminDeliveryAndNoDispute(boolean admin, String status, String code) {
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var current = mock(RequisitionActorContext.Current.class);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(admin);
        when(repository.lockHeader(1)).thenReturn(new RequisitionHandoverRepository.Header(
                1, "R", "PERSONAL", "WAITING_HANDOVER", 2, 0, "{}", null));
        when(repository.hasApprovedDecision(1, 2)).thenReturn(true);
        when(repository.lockAllocation(1, 3)).thenReturn(new RequisitionHandoverRepository.Allocation(
                3, 1, 4, 5, 6, 7, status, 0, "{}", null));
        when(db.queryForList(org.mockito.Mockito.contains("HANDOVER_EXCEPTION"),
                org.mockito.Mockito.eq(Long.class), org.mockito.Mockito.eq(3L))).thenReturn(List.of(9L));
        var handover = new RequisitionHandoverService(db, repository, new ObjectMapper(), Clock.systemUTC(),
                actors, null, null, null, null);
        assertThatThrownBy(() -> handover.proxySnapshot(actor, 1, 3, false))
                .isInstanceOf(RequisitionFailure.class).hasMessage(code);
    }

    @ParameterizedTest
    @CsvSource({"BORROW,SHARED", "REQUISITION,STORAGE"})
    void unsupportedCustodyRejectedBeforeAllocation(String type, String custody) {
        var target = mock(ItemTargetChangeInput.Target.class);
        when(target.custodyType()).thenReturn(custody);
        when(repository.lockHeader(1)).thenReturn(new RequisitionHandoverRepository.Header(
                1, "R", type, "WAITING_HANDOVER", 2, 0, "{}", null));
        assertThatThrownBy(() -> service.validateChangedTarget(1, 2, target))
                .hasMessage("TARGET_CHANGE_CUSTODY_INVALID");
        verify(repository, never()).lockAllocation(1, 2);
    }

    @Test
    void missingRequestOrAllocationAndUnapprovedVersionPreventHandover() {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "header", 1L))
                .hasMessage("REQUISITION_UNAVAILABLE");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "item", 1L, 2L))
                .hasMessage("REQUISITION_UNAVAILABLE");
        var header = new RequisitionHandoverRepository.Header(1, "R", "REQUISITION", "WAITING_HANDOVER", 2, 0, "{}", null);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "approved", header))
                .hasMessage("REQUISITION_NOT_APPROVED");
        var current = mock(RequisitionActorContext.Current.class);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "warehouse", current, header))
                .hasMessage("REQUISITION_FORBIDDEN");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "event", null, current, "event",
                item, "A", "x".repeat(1001), Role.EMPLOYEE)).hasMessage("HANDOVER_EVIDENCE_TOO_LONG");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"2,CANCELLED", "1,UNFULFILLABLE"})
    void terminalProgressDifferentiatesPartialCancellation(long cancelled, String expected) {
        when(repository.totals(1)).thenReturn(new RequisitionHandoverRepository.Totals(2, 0, 0, 0, cancelled));
        ReflectionTestUtils.invokeMethod(service, "progress", 1L);
        verify(db).update(contains("request_status=?"), eq(expected), any(), any(), eq(1L));
    }
}
