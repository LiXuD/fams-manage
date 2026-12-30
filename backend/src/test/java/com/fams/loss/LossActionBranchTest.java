package com.fams.loss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LossActionBranchTest {
    @ParameterizedTest
    @CsvSource({"true,true,true,true,true", "false,true,true,true,true", "false,true,false,true,false",
            "false,false,true,false,false", "true,false,true,true,false"})
    void pendingRightsDependOnCreatorAdminAndPhotoAvailability(boolean admin, boolean creator,
            boolean photos, boolean cancel, boolean addPhoto) {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.id()).thenReturn(1L);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(admin);
        var report = mock(LossReadRepository.Report.class);
        when(report.creatorAccountId()).thenReturn(creator ? 1L : 2L);
        when(report.reportStatus()).thenReturn("PENDING_ADMIN_DECISION");
        var result = new LossReportPolicy(null, null, null).actions(current, report, null, null, photos, false);
        assertThat(result.decide()).isEqualTo(admin);
        assertThat(result.cancel()).isEqualTo(cancel);
        assertThat(result.addPhoto()).isEqualTo(addPhoto);
    }

    @ParameterizedTest
    @CsvSource({"1,true", "2,false"})
    void onlyCurrentWarehouseOwnerCanSearchWhileVerifying(long processor, boolean search) {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.id()).thenReturn(1L);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        var report = mock(LossReadRepository.Report.class);
        when(report.processorAccountId()).thenReturn(processor);
        when(report.reportStatus()).thenReturn("VERIFYING");
        var result = new LossReportPolicy(null, null, null).actions(current, report, null, null, false, false);
        assertThat(result.search()).isEqualTo(search);
    }
}
