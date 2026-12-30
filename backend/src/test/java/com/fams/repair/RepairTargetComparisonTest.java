package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetRepairPort;
import com.fams.loan.LoanRepairPort;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class RepairTargetComparisonTest {
    private final RepairReadRepository repository = mock(RepairReadRepository.class);
    private final RepairReadRows.Header header = mock(RepairReadRows.Header.class);
    private final AssetRepairPort assets = mock(AssetRepairPort.class);
    private final LoanRepairPort loans = mock(LoanRepairPort.class);
    private final RepairFactoryService factory = mock(RepairFactoryService.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final RepairService service = new RepairService(db, repository, null, json, Clock.systemUTC(),
            null, assets, loans, null, null, null, null, factory);

    @BeforeEach
    void processing() {
        when(repository.lockedHeader(1)).thenReturn(header);
        when(header.id()).thenReturn(1L);
        when(header.assetId()).thenReturn(2L);
        when(header.repairStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(header.processorAccountId()).thenReturn(4L);
    }

    @Test
    void wrongAssetCannotResolveRecipient() {
        assertThatThrownBy(() -> service.validateChangedReturnTarget(1, 3, json.createObjectNode()))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_RETURN_TARGET_CHANGED");
        verifyNoInteractions(assets);
    }

    @ParameterizedTest
    @CsvSource({"PERSONAL,false", "SHARED,false", "PERSONAL,true", "SHARED,true"})
    void unchangedTargetUsesEitherLatestApprovalOrOriginalCustody(String custody, boolean approved) {
        String person = "PERSONAL".equals(custody) ? "responsibleEmployeeId" : "departmentResponsibleEmployeeId";
        when(header.sourceSnapshotJson()).thenReturn(json.writeValueAsString(Map.of(
                "custodyType", custody, person, approved ? "99" : "3", "usingOrganizationId", "4", "locationId", "5")));
        if (approved) {
            var latest = mock(RepairReadRows.Target.class);
            when(latest.targetJson()).thenReturn(json.writeValueAsString(Map.of(
                    "custodyType", custody, "employeeId", "3", "organizationId", "4", "locationId", "5")));
            when(repository.latestApprovedTarget(1)).thenReturn(latest);
        }
        assertThatThrownBy(() -> validate(custody, "3", "4", "5"))
                .isInstanceOf(RepairFailure.class).hasMessage("TARGET_CHANGE_UNCHANGED");
        assertThatCode(() -> validate(custody, "6", "4", "5")).doesNotThrowAnyException();
        assertThatCode(() -> validate(custody, "3", "6", "5")).doesNotThrowAnyException();
        assertThatCode(() -> validate(custody, "3", "4", "6")).doesNotThrowAnyException();
        String other = "PERSONAL".equals(custody) ? "SHARED" : "PERSONAL";
        assertThatCode(() -> validate(other, "3", "4", "5")).doesNotThrowAnyException();
    }

    private void validate(String custody, String employee, String org, String location) {
        var target = new AssetRepairPort.ReturnTarget(custody, employee, "人员", 1, org, "部门", 1,
                location, "位置", 1, "7");
        when(assets.approvedReturnTarget(eq(2L), eq(0L), anyString(), anyString())).thenReturn(target);
        service.validateChangedReturnTarget(1, 2, json.valueToTree(target));
    }

    @ParameterizedTest
    @CsvSource({"false,5,6,7", "true,,,", "true,8,6,7", "true,5,8,7", "true,5,6,8"})
    void changedLoanCannotBeInherited(boolean frozen, Long id, Long borrower, Long org) {
        when(db.queryForList(contains("FOR UPDATE"), eq(Long.class), eq(4L))).thenReturn(List.of(4L));
        when(factory.dispatchedLossScrapVersion(1, 3, 2)).thenReturn(7L);
        if (frozen) {
            when(header.loanSnapshotJson()).thenReturn(json.writeValueAsString(loan(5, 6, 7)));
        }
        if (id != null) {
            when(loans.open(2)).thenReturn(loan(id, borrower, org));
        }
        assertThat(service.factoryLossScrap(1, 3, 2, 4)).isNull();
    }

    private LoanRepairPort.Context loan(long id, long borrower, long org) {
        return new LoanRepairPort.Context(id, 1, borrower, org, LocalDate.of(2026, 1, 1));
    }

    @Test
    void missingRoundOrInactiveProcessorDoesNotTouchLoan() {
        when(factory.dispatchedLossScrapVersion(1, 3, 2)).thenReturn(null);
        assertThat(service.factoryLossScrap(1, 3, 9, 4)).isNull();
        assertThat(service.factoryLossScrap(1, 3, 2, 9)).isNull();
        assertThat(service.factoryLossScrap(1, 3, 2, 4)).isNull();
        when(db.queryForList(contains("FOR UPDATE"), eq(Long.class), eq(4L))).thenReturn(List.of(4L));
        assertThat(service.factoryLossScrap(1, 3, 2, 4)).isNull();
        when(header.repairStatus()).thenReturn("CLOSED");
        assertThat(service.factoryLossScrap(1, 3, 2, 4)).isNull();
        verifyNoInteractions(loans);
    }
}
