package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class ScrapVisibilityBoundaryTest {
    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"ASSET_ADMIN", "WAREHOUSE_OPERATOR", "DEPARTMENT_ASSET_MANAGER", "EMPLOYEE"})
    void auditOnlyDoesNotMaskAnAdditionalBusinessRole(Role business) {
        var reader = actor(Set.of(Role.AUDIT_READ_ONLY));
        assertThat(ScrapReadService.auditOnly(reader)).isTrue();
        assertThat(ScrapReadService.auditOnly(actor(Set.of(Role.AUDIT_READ_ONLY, business)))).isFalse();
        var request = row("STANDALONE", "EXECUTED");
        var details = details("PENDING_DISPOSITION", 1);
        assertThat(new ScrapActionPolicy(reader, request, details).actions()).isEqualTo(ScrapViews.denied());
    }

    @ParameterizedTest
    @CsvSource({"STANDALONE,EXECUTED,1,true,true", "REPAIR,EXECUTED,2,false,true",
            "REPAIR,PROCESSING,1,false,false", "LOSS,EXECUTED,1,false,false"})
    void dispositionRequiresPhysicalSourceExecutedStateAndCurrentProcessor(
            String source, String status, long processor, boolean dispose, boolean reverse) {
        var operator = actor(Set.of(Role.WAREHOUSE_OPERATOR));
        var actions = new ScrapActionPolicy(operator, row(source, status), details("PENDING_DISPOSITION", processor)).actions();
        assertThat(actions.dispose()).isEqualTo(dispose);
        assertThat(actions.initiateReversal()).isEqualTo(reverse);
        assertThat(actions.initiateRecovery()).isFalse();
    }

    @Test
    void newRecoveryOrReversalIsBlockedByExistingFollowUp() {
        var employee = actor(Set.of(Role.EMPLOYEE));
        var request = row("LOSS", "EXECUTED");
        var details = details("LOSS_WRITTEN_OFF", 2);
        assertThat(new ScrapActionPolicy(employee, request, details).actions().initiateRecovery()).isTrue();
        var recovery = org.mockito.Mockito.mock(ScrapReadRows.RecoveryRow.class);
        var open = new ScrapReadRows.Details(null, details.disposition(), null, null, recovery);
        assertThat(new ScrapActionPolicy(employee, request, open).actions().initiateRecovery()).isFalse();
        var reversal = org.mockito.Mockito.mock(ScrapReadRows.ReversalRow.class);
        var pending = new ScrapReadRows.Details(null, details("PENDING_DISPOSITION", 2).disposition(),
                null, reversal, null);
        assertThat(new ScrapActionPolicy(employee, row("REPAIR", "EXECUTED"), pending).actions().initiateReversal())
                .isFalse();
    }

    private RequisitionActorContext.Current actor(Set<Role> roles) {
        return new RequisitionActorContext.Current(1, "operator", 2, 3, roles);
    }

    private ScrapReadRows.RequestRow row(String source, String status) {
        return new ScrapReadRows.RequestRow(4, 5, 1, 2L, source, null, "{}", "报废", "损坏", "回收",
                status, "{}", "{}", 1, 1, 1, null, null);
    }

    private ScrapReadRows.Details details(String status, long owner) {
        var disposition = new ScrapReadRows.DispositionRow(status, null, 1, "{}", null, owner);
        return new ScrapReadRows.Details(null, disposition, null, null, null);
    }
}
