package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Instant;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class RepairAssetLifecycleTest {
    private static final String SOURCE = "{\"custodyType\":\"PERSONAL\"}";
    private static final String CHANGED = "REPAIR_ASSET_CHANGED";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final AssetHandoverPort identity = mock(AssetHandoverPort.class);
    private final AssetRepairPort service = new AssetRepairPort(db, new ObjectMapper(), mapper, identity);

    @Test
    void missingAndStaleAssetsHaveDifferentFailures() {
        reject("ASSET_NOT_FOUND", () -> service.requireSubmitted(1, 0));
        locked("ACTIVE", "NORMAL", "IN_USE");
        reject(CHANGED, () -> service.requireSubmitted(1, 2));
    }

    @ParameterizedTest
    @CsvSource({"DRAFT,NORMAL,UNDER_REPAIR", "ACTIVE,LOST,UNDER_REPAIR", "ACTIVE,NORMAL,SCRAPPED"})
    void unavailableCardCannotEnterOrLeaveRepair(String stage, String exception, String lifecycle) {
        locked(stage, exception, lifecycle);
        reject(CHANGED, () -> service.requireSubmitted(1, 0));
        reject(CHANGED, () -> service.beginInitialRepair(1, false));
        reject(CHANGED, () -> service.checkRepairIdentity(1, 0, "A"));
        reject(CHANGED, () -> service.checkRepairPhysical(1, 0, "A", 2, 3));
        reject(CHANGED, () -> service.accept(1, 0, "A", 2, 3, 4, Instant.EPOCH));
        reject(CHANGED, () -> service.acceptAway(1, 0, "A", 2, 3, 4, 5, Instant.EPOCH));
        reject(CHANGED, () -> service.closeInPlace(1, 0, SOURCE, "A", 2, 3, 4, Instant.EPOCH));
        reject(CHANGED, () -> service.closeToStorage(1, 0, "A", 2, 3, 4, 5, 6, 7, Instant.EPOCH));
        reject("REPAIR_RETURN_TARGET_CHANGED", () -> service.returnTarget(1, 0, SOURCE));
        reject("REPAIR_RETURN_SOURCE_CHANGED", () -> service.damagedReturnSource(1, 0, 3, 2));
        verifyNoInteractions(identity, mapper);
    }

    @ParameterizedTest
    @CsvSource({"PERSONAL,,,,3,2", "STORAGE,1,,,3,2", "STORAGE,,1,,3,2", "STORAGE,,,1,3,2",
            "STORAGE,,,,4,2", "STORAGE,,,,3,4"})
    void damagedReturnRequiresExactStorageAndNoResidualUserCustody(
            String custody, Long org, Long employee, Long department, Long warehouse, Long location) {
        var row = locked("ACTIVE", "NORMAL", "UNDER_REPAIR");
        when(row.custodyType()).thenReturn(custody);
        when(row.usingOrganizationId()).thenReturn(org);
        when(row.responsibleEmployeeId()).thenReturn(employee);
        when(row.departmentResponsibleEmployeeId()).thenReturn(department);
        when(row.storageWarehouseId()).thenReturn(warehouse);
        when(row.currentLocationId()).thenReturn(location);
        reject("REPAIR_RETURN_SOURCE_CHANGED", () -> service.damagedReturnSource(1, 0, 3, 2));
    }

    @Test
    void inPlaceRepairRequiresFrozenLocationCustodyAndSupportedLifecycle() {
        var row = locked("ACTIVE", "NORMAL", "UNDER_REPAIR");
        reject(CHANGED, () -> service.closeInPlace(1, 0, SOURCE, "A", 8, 3, 4, Instant.EPOCH));
        when(row.custodyType()).thenReturn("STORAGE");
        reject(CHANGED, () -> service.closeInPlace(1, 0, SOURCE, "A", 2, 3, 4, Instant.EPOCH));
        when(row.storageWarehouseId()).thenReturn(3L);
        when(db.queryForObject(contains("FROM fams_location"), eq(Long.class), eq(2L))).thenReturn(1L);
        when(db.queryForObject(contains("FROM fams_warehouse"), eq(Long.class), eq(3L), eq(2L))).thenReturn(1L);
        String frozen = """
                {"custodyType":"STORAGE","warehouseId":3,"locationId":2,"lifecycle":"SCRAPPED"}
                """;
        reject("REPAIR_RETURN_TARGET_CHANGED",
                () -> service.closeInPlace(1, 0, frozen, "A", 2, 3, 4, Instant.EPOCH));
    }

    @Test
    void recoveryNeedsAnEligibleAssetMatchingLossLockAndWarehouseRole() {
        var actor = mock(RequisitionActorContext.Current.class);
        var row = locked("ACTIVE", "NORMAL", "SCRAPPED");
        reject("REPAIR_ROLE_REQUIRED", () -> service.lossRecoverySubmission(actor, 1, 0, 3, 4, 5));
        when(actor.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        reject("REPAIR_LOSS_LOCK_CHANGED", () -> service.lossRecoverySubmission(actor, 1, 0, 3, 4, 5));
        when(row.lifecycleStatus()).thenReturn("IN_USE");
        reject("REPAIR_LOSS_LOCK_CHANGED", () -> service.lossRecoverySubmission(actor, 1, 0, 3, 4, 5));
    }

    @Test
    void submissionRequiresScopeVersionAndCurrentLocation() {
        var actor = mock(RequisitionActorContext.Current.class);
        when(actor.employeeId()).thenReturn(7L);
        when(actor.organizationId()).thenReturn(8L);
        var row = locked("ACTIVE", "NORMAL", "IN_USE");
        reject("REPAIR_ASSET_NOT_ELIGIBLE", () -> service.submission(actor, 1, 0));
        when(actor.has(Role.DEPARTMENT_ASSET_MANAGER)).thenReturn(true);
        reject("REPAIR_ASSET_NOT_ELIGIBLE", () -> service.submission(actor, 1, 0));
        when(actor.globalApplicant()).thenReturn(true);
        reject(CHANGED, () -> service.submission(actor, 1, 3));
        reject(CHANGED, () -> service.accept(1, 0, "A", 9, 3, 4, Instant.EPOCH));
        when(row.cardStage()).thenReturn("DRAFT");
        reject(CHANGED, () -> service.submission(actor, 1, 0));
    }

    @Test
    void initialRepairRejectsForeignSourceAndLostUpdate() {
        var row = locked("ACTIVE", "NORMAL", "IN_USE");
        reject(CHANGED, () -> service.beginInitialRepair(1, false));
        when(row.sourceText()).thenReturn("INITIAL_IMPORT");
        reject(CHANGED, () -> service.beginInitialRepair(1, true));
        verify(db).update(startsWith("UPDATE fams_asset"), eq("FACTORY_REPAIR"), eq(1L));
        verifyNoInteractions(mapper);
    }

    private AssetRepairPort.AssetState locked(String stage, String exception, String lifecycle) {
        var row = mock(AssetRepairPort.AssetState.class);
        when(row.cardStage()).thenReturn(stage);
        when(row.exceptionStatus()).thenReturn(exception);
        when(row.lifecycleStatus()).thenReturn(lifecycle);
        when(row.currentLocationId()).thenReturn(2L);
        when(row.custodyType()).thenReturn("PERSONAL");
        when(row.usingOrganizationId()).thenReturn(null);
        when(row.storageWarehouseId()).thenReturn(null);
        when(row.responsibleEmployeeId()).thenReturn(null);
        when(row.departmentResponsibleEmployeeId()).thenReturn(null);
        doReturn(List.of(row)).when(db).query(contains("FROM fams_asset a"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        return row;
    }

    private void reject(String code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(code);
        verify(db, never()).update(startsWith("UPDATE fams_asset SET lifecycle_status='IN_STOCK'"), any(Object[].class));
    }
}
