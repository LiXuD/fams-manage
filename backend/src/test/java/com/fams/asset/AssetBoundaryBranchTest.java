package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.util.Set;
import com.fams.masterdata.AssetMasterDataPort;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AssetBoundaryBranchTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AssetRepository repository = mock(AssetRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetRepairPort repairs = new AssetRepairPort(db, json, null, null);

    @Test
    void initialImportConsumesTheReservationForTheInsertedCard() {
        var master = mock(AssetMasterDataPort.class);
        var port = new AssetInitialPublicationPort(mock(AssetMapper.class), repository, master,
                mock(AssetSecretCodec.class), json, null, null, null, List.of());
        var asset = mock(AssetInitialPublicationPort.InitialAsset.class);
        when(asset.name()).thenReturn("设备");
        when(asset.state()).thenReturn("在库");
        when(asset.categoryId()).thenReturn(5L);
        when(master.reserveAssetCodes(5L, 1)).thenReturn(List.of(new AssetMasterDataPort.AllocatedAssetCode(7, "A01")));
        when(repository.insertInitial(any())).thenReturn(11L);
        var context = new AssetInitialPublicationPort.Context(UUID.randomUUID(), 2, 1, "importer",
                3, LocalDate.EPOCH, Instant.EPOCH, 1, "UTC");

        assertThat(port.create(asset, context)).isEqualTo(new AssetInitialPublicationPort.Created(11, "A01"));
        var order = org.mockito.Mockito.inOrder(repository, master);
        order.verify(repository).insertInitial(any());
        order.verify(master).markUsed(7L);
    }

    @Test
    void absentExtensionsDoNotRequireCategoryLookup() {
        validate(null, null);
        validate(null, Map.of());
        verifyNoInteractions(repository);
    }

    @Test
    void rejectMissingCategoryMalformedTemplateAndUnknownOrNullValues() {
        var fields = Map.<String, Object>of("serial", "abc");
        invalid(null, fields);
        invalid(1L, fields);
        when(repository.categoryTemplate(1L)).thenReturn("{}");
        invalid(1L, fields);
        when(repository.categoryTemplate(1L)).thenReturn("[{\"key\":\"serial\",\"type\":\"TEXT\"}]");
        invalid(1L, Map.of("unknown", "abc"));
        invalid(1L, Collections.singletonMap("serial", null));
    }

    @Test
    void historicalDuplicateKeysKeepTheFirstDeclaredType() {
        when(repository.categoryTemplate(1L)).thenReturn("""
                [{"key":"serial","type":"TEXT"},{"key":"serial","type":"NUMBER"}]
                """);
        assertThatCode(() -> validate(1L, Map.of("serial", "abc"))).doesNotThrowAnyException();
        invalid(1L, Map.of("serial", 123));
    }

    private void validate(Long category, Map<String, Object> fields) {
        var service = new AssetService(repository, null, null, json, Clock.systemUTC(), "test");
        ReflectionTestUtils.invokeMethod(service, "validateExtensions", category, fields);
    }

    private void invalid(Long category, Map<String, Object> fields) {
        var error = assertThrows(AssetOperationException.class, () -> validate(category, fields));
        assertThat(error.code()).isEqualTo("ASSET_EXTENSION_INVALID");
        assertThat(error.status()).isEqualTo(400);
    }

    @ParameterizedTest
    @CsvSource({"IN_USE,PERSONAL,false", "IN_STOCK,PERSONAL,true", "IN_USE,OTHER,true"})
    void invalidCustodyIsRejectedBeforeLocking(String lifecycle, String custody, boolean versioned) {
        var source = mock(AssetTransferPort.Snapshot.class);
        when(source.lifecycleStatus()).thenReturn(lifecycle);
        var versions = versioned ? AssetTransferPort.ReferenceVersions.fromWire(Map.of()) : null;
        var target = new AssetTransferPort.Target(null, custody, null, null, null, 1, versions);
        var transfers = new AssetTransferPort(db, null, json);
        assertThatThrownBy(() -> transfers.validateTarget(source, target))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("TRANSFER_TARGET_INVALID");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"IN_STOCK,PERSONAL", "IN_USE,STORAGE", "BORROWED,PERSONAL", "IN_USE,PERSONAL"})
    void approvedAndProxyDeliveryProtectCustodyBorrowerAndBinRestrictions(String lifecycle, String custody)
            throws Exception {
        var row = new AssetRepairPort.AssetState(1, "A01", "设备", 2, "UNDER_REPAIR", "PERSONAL",
                3L, 3L, 4L, null, null, 5L, "office", "ACTIVE", "NORMAL", null);
        doReturn(List.of(row)).when(db).query(contains("FROM fams_asset a"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        String source = """
                {"custodyType":"PERSONAL","lifecycle":"%s","responsibleEmployeeId":4,
                 "usingOrganizationId":3,"locationId":5}
                """.formatted(lifecycle);
        String target = """
                {"custodyType":"%s","employeeId":6,"organizationId":3,"locationId":8,"receiverAccountId":7,
                 "employeeVersion":1,"organizationVersion":1,"locationVersion":1}
                """.formatted(custody);
        if ("IN_USE".equals(lifecycle) && "PERSONAL".equals(custody)) {
            activeBinAndRecipient();
        }
        String changed = "REPAIR_RETURN_TARGET_CHANGED";
        assertThatThrownBy(() -> repairs.approvedReturnTarget(1, 2, source, target))
                .isInstanceOf(AssetHandoverPort.Failure.class)
                .hasMessage("BORROWED".equals(lifecycle) ? "REPAIR_LOAN_BORROWER_CHANGE_FORBIDDEN" : changed);
        assertThatThrownBy(() -> repairs.proxyReturnTarget(1, 2, source, target))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(changed);
    }

    private void activeBinAndRecipient() throws Exception {
        doAnswer(call -> {
            var mapper = (DataClassRowMapper<?>) call.getArgument(1);
            String employee = """
                    {"name":"user","version":1,"organizationId":3,"status":"ACTIVE","organizationName":"dept",
                     "organizationVersion":1,"organizationStatus":"ACTIVE"}
                    """;
            return List.of(json.readValue(employee, mapper.getMappedClass()));
        }).when(db).query(contains("FROM fams_employee"), ArgumentMatchers.<RowMapper<?>>any(), eq(6L));
        when(db.queryForList(contains("fams_system_account"), eq(Long.class), any(Object[].class)))
                .thenReturn(List.of(7L));
        when(db.queryForList(contains("SELECT version FROM fams_location"), eq(Long.class), eq(8L)))
                .thenReturn(List.of(1L));
        var location = mock(ResultSet.class);
        when(location.getString("status")).thenReturn("ACTIVE");
        when(location.getString("location_type")).thenReturn("BIN");
        when(location.getLong("version")).thenReturn(1L);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(location, 0)))
                .when(db).query(contains("FROM fams_location"), ArgumentMatchers.<RowMapper<?>>any(), eq(8L));
    }

    @Test
    void optionalReferencesMayBeAbsentButExplicitVersionMustMatch() {
        var service = new AssetService(repository, null, null, json, Clock.systemUTC(), "test");
        var row = mock(AssetLedgerRow.class);
        when(row.categoryId()).thenReturn(null);
        when(row.brandId()).thenReturn(null);
        when(row.manufacturerId()).thenReturn(null);
        ReflectionTestUtils.invokeMethod(service, "validateReferences", row);
        verifyNoInteractions(repository);
        when(row.categoryId()).thenReturn(1L);
        when(row.brandId()).thenReturn(2L);
        when(row.manufacturerId()).thenReturn(3L);
        var active = new AssetLockedReference(7, "ACTIVE", null);
        when(repository.category(1)).thenReturn(active);
        when(repository.brand(2)).thenReturn(active);
        when(repository.manufacturer(3)).thenReturn(active);
        ReflectionTestUtils.invokeMethod(service, "validateReferences", row);
        org.mockito.Mockito.verify(repository).manufacturer(3);
        var error = assertThrows(AssetOperationException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "validatedReference", "2", 6L, "brand"));
        assertThat(error.code()).isEqualTo("ASSET_REFERENCE_VERSION_CONFLICT");
    }

    @ParameterizedTest
    @CsvSource({"false,3,false", "true,4,false", "true,3,true"})
    void departmentManagerOnlyReportsWithinOwnOrganization(boolean manager, long org, boolean eligible) {
        var losses = mock(AssetLossRepository.class);
        var port = new AssetLossPort(null, losses, json, null);
        var actor = new RequisitionActorContext.Current(1, "user", 2, org,
                manager ? Set.of(Role.DEPARTMENT_ASSET_MANAGER) : Set.of());
        when(losses.findLocked(5)).thenReturn(new AssetLossRepository.AssetState(5, "A", "asset", 0,
                "IN_USE", "SHARED", 3L, null, 8L, null, 9L, "ACTIVE", "NORMAL", null, null));
        if (eligible) {
            assertThat(json.readTree(port.submission(actor, 5, 0)).path("assetCode").asText()).isEqualTo("A");
        } else {
            assertThatThrownBy(() -> port.submission(actor, 5, 0))
                    .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("LOSS_ASSET_NOT_ELIGIBLE");
        }
    }
}
