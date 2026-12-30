package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import java.time.Instant;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class LossRecoveryGuardTest {
    private final AssetLossRepository repository = mock(AssetLossRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetLossPort port = new AssetLossPort(null, repository, json, null);

    @ParameterizedTest
    @CsvSource({"DRAFT,LOST,FACTORY_REPAIR,1", "ACTIVE,LOST,IN_USE,1",
            "ACTIVE,NORMAL,FACTORY_REPAIR,1", "ACTIVE,LOST,FACTORY_REPAIR,2"})
    void factoryRecoveryRechecksEveryFrozenAssetField(String stage, String exception, String lifecycle, long version) {
        lock(stage, exception, lifecycle, version, "PERSONAL", 3L, null, null);
        reject("LOSS_ASSET_CHANGED", () -> port.requireFactoryRecovery(1, 1));
    }

    @Test
    void vanishedOrNoLongerLostCardsAreUnavailable() {
        reject("ASSET_NOT_FOUND", () -> port.requireOriginalRecovery(1, 1, "LOST", "{}"));
        reject("LOSS_ASSET_CHANGED", () -> port.requireLost(1));
        for (var stage : new String[] {"DRAFT", "ACTIVE"}) {
            lock(stage, "NORMAL", "IN_USE", 1, "PERSONAL", 3L, null, null);
            reject("LOSS_ASSET_CHANGED", () -> port.requireLost(1));
            reject("LOSS_ASSET_CHANGED", () -> port.requireOriginalRecovery(1, 1, "LOST", "{}"));
        }
        lock("ACTIVE", "LOST", "SCRAPPED", 1, "PERSONAL", 3L, null, null);
        reject("LOSS_ASSET_CHANGED", () -> port.requireLost(1));
        reject("LOSS_ASSET_CHANGED", () -> port.requireOriginalRecovery(1, 1, "LOST", "{}"));
        lock("ACTIVE", "LOST", "IN_USE", 2, "PERSONAL", 3L, null, null);
        reject("LOSS_ASSET_CHANGED", () -> port.requireOriginalRecovery(1, 1, "LOST", "{}"));
    }

    @ParameterizedTest
    @CsvSource({"PERSONAL,3,", "SHARED,,3", "PERSONAL,,", "SHARED,,"})
    void personalAndSharedRecoveryNeedTheirOwnActiveCustodian(String custody, Long personal, Long shared) {
        var row = lock("ACTIVE", "LOST", "IN_USE", 1, custody, personal, shared, null);
        reject("LOSS_LINKED_RECOVERY_REQUIRED", () -> port.requireOriginalRecovery(1, 1, "LOST", "{}"));
        String snapshot = original(row);
        reject("LOSS_CUSTODIAN_CHANGED", () -> port.requireOriginalRecovery(1, 1, "LOST", snapshot));
        if (personal != null || shared != null) {
            when(repository.lockActiveCustodian(3L, 2L)).thenReturn(true);
            assertThatCode(() -> port.requireOriginalRecovery(1, 1, "LOST", snapshot)).doesNotThrowAnyException();
        }
    }

    @Test
    void stockRequiresOriginalActiveWarehouseAndCurrentLocationVersion() {
        var row = lock("ACTIVE", "LOST", "IN_STOCK", 1, "STORAGE", null, null, 4L);
        String snapshot = original(row);
        reject("LOSS_CUSTODIAN_CHANGED", () -> port.requireOriginalRecovery(1, 1, "LOST", snapshot));
        when(repository.lockActiveWarehouse(4L)).thenReturn(true);
        reject("LOSS_LOCATION_CHANGED", () -> recover(snapshot, 6));
        reject("LOSS_LOCATION_CHANGED", () -> recover(snapshot, 5));
        for (var place : new AssetLossRepository.LocationState[] {
                new AssetLossRepository.LocationState("DISABLED", 2, 4L),
                new AssetLossRepository.LocationState("ACTIVE", 1, 4L),
                new AssetLossRepository.LocationState("ACTIVE", 2, 8L)}) {
            when(repository.lockLocation(5)).thenReturn(place);
            reject("LOSS_LOCATION_CHANGED", () -> recover(snapshot, 5));
        }
        when(repository.lockLocation(5)).thenReturn(new AssetLossRepository.LocationState("ACTIVE", 2, 4L));
        assertThatCode(() -> recover(snapshot, 5)).doesNotThrowAnyException();
    }

    private void recover(String snapshot, long location) {
        port.validateOriginalRecovery(1, 1, "LOST", snapshot, "A01", "S", location, 2);
    }

    private AssetLossRepository.AssetState lock(String stage, String exception, String lifecycle, long version,
            String custody, Long personal, Long shared, Long warehouse) {
        var row = new AssetLossRepository.AssetState(1, "A01", "设备", version, lifecycle, custody,
                warehouse == null ? 2L : null, personal, shared, warehouse, 5L, stage, exception, "S", null);
        when(repository.findLocked(1)).thenReturn(row);
        return row;
    }

    private String original(AssetLossRepository.AssetState row) {
        return json.createObjectNode().put("lifecycle", row.lifecycleStatus()).put("custodyType", row.custodyType())
                .put("usingOrganizationId", row.usingOrganizationId()).put("locationId", row.currentLocationId())
                .put("responsibleEmployeeId", row.responsibleEmployeeId())
                .put("departmentResponsibleEmployeeId", row.departmentResponsibleEmployeeId())
                .put("warehouseId", row.storageWarehouseId()).toString();
    }

    private void reject(String code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(code);
    }

    @ParameterizedTest
    @CsvSource({"CANCELLED,IN_USE,false,false", "CANCELLED,FACTORY_REPAIR,false,false",
            "ACTIVE,IN_USE,true,false", "ACTIVE,FACTORY_REPAIR,false,true"})
    void onlyActiveCardsOfferRecoveryOrFactoryScrap(String stage, String lifecycle, boolean recover, boolean scrap) {
        when(repository.recoveryDetails(1)).thenReturn(new AssetLossRepository.RecoveryDetails(
                "A", null, 1, lifecycle, "LOST", stage, 5L, "办公室", 2L));
        var view = port.recoveryView(1);
        assertThat(view.eligible()).isEqualTo(recover);
        assertThat(view.factoryScrapEligible()).isEqualTo(scrap);
    }

    @Test
    void linkedRecoveryRequiresDestinationLifecycleAndUnchangedCustody() {
        var stock = original(lock("ACTIVE", "LOST", "IN_STOCK", 1, "STORAGE", null, null, 4L));
        reject("LOSS_RETURN_SOURCE_REQUIRED", () -> port.requireReturnRecovery(1, 1, "LOST", stock));
        var loan = original(lock("ACTIVE", "LOST", "BORROWED", 1, "PERSONAL", 6L, null, null));
        reject("LOSS_TRANSFER_SOURCE_REQUIRED", () -> port.requireTransferRecovery(1, 1, "LOST", loan));
        lock("ACTIVE", "LOST", "BORROWED", 1, "PERSONAL", 7L, null, null);
        reject("LOSS_RETURN_SOURCE_CHANGED", () -> port.requireReturnRecovery(1, 1, "LOST", loan));
        var use = original(lock("ACTIVE", "LOST", "IN_USE", 1, "PERSONAL", 6L, null, null));
        lock("ACTIVE", "LOST", "IN_USE", 1, "PERSONAL", 7L, null, null);
        reject("LOSS_TRANSFER_SOURCE_CHANGED", () -> port.requireTransferRecovery(1, 1, "LOST", use));
    }

    @Test
    void singleEligibleCardOnlyAppearsOnFirstPage() {
        var actor = mock(RequisitionActorContext.Current.class);
        var row = lock("ACTIVE", "NORMAL", "IN_USE", 0, "PERSONAL", 3L, null, null);
        when(repository.eligibleAsset(1, false, 0, false, 0)).thenReturn(row);
        assertThat(port.eligibleAsset(actor, 1, 1, 10).items()).hasSize(1);
        var next = port.eligibleAsset(actor, 1, 2, 10);
        assertThat(next.items()).isEmpty();
        assertThat(next.total()).isOne();
        reject("LOSS_ASSET_CHANGED", () -> port.initialLossSnapshot(1));
    }

    @Test
    void conditionalTransitionFailureDoesNotRecordAssetEvent() {
        var db = mock(JdbcTemplate.class);
        var mapper = mock(AssetMapper.class);
        var writes = new AssetLossPort(db, repository, json, mapper);
        lock("ACTIVE", "NORMAL", "IN_USE", 1, "PERSONAL", 3L, null, null);
        reject("LOSS_ASSET_CHANGED", () -> writes.searching(1, 1, 3, 4, Instant.EPOCH, null));
        lock("ACTIVE", "SEARCHING", "IN_USE", 1, "PERSONAL", 3L, null, null);
        reject("LOSS_ASSET_CHANGED", () -> writes.confirmedLost(1, 1, 3, 4, Instant.EPOCH, null));
        var stock = original(lock("ACTIVE", "LOST", "IN_STOCK", 1, "STORAGE", null, null, 4L));
        when(repository.lockActiveWarehouse(4L)).thenReturn(true);
        when(repository.lockLocation(5)).thenReturn(new AssetLossRepository.LocationState("ACTIVE", 2, 4L));
        reject("LOSS_ASSET_CHANGED", () -> writes.recoverOriginal(1, 1, "LOST", stock, "A01", "S", 5, 2, 3, 4, Instant.EPOCH));
        reject("LOSS_LOCATION_CHANGED", () -> writes.validateTransferRecovery(1, 1, "LOST", stock, "A01", "S", 5, 2));
        reject("LOSS_ASSET_CHANGED", () -> ReflectionTestUtils.invokeMethod(writes, "clearRecoveryException",
                1L, 1L, 5L, 3L, 4L, Instant.EPOCH, "LOSS_RECOVERED_FOR_TRANSFER"));
        verifyNoInteractions(mapper);
    }
}
