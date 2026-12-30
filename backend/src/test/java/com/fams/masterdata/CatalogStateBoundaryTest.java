package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.Manufacturer;
import com.fams.product.contract.model.ManufacturerUpdateRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class CatalogStateBoundaryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private final CatalogWrites writes = mock(CatalogWrites.class);
    private final MasterDataFingerprint fingerprint = mock(MasterDataFingerprint.class);
    private final ManufacturerRepository manufacturers = mock(ManufacturerRepository.class);
    private final ManufacturerService manufacturer = new ManufacturerService(manufacturers, writes,
            fingerprint, json, clock);
    private final BrandRepository brands = mock(BrandRepository.class);
    private final BrandService brand = new BrandService(brands, manufacturers, writes, fingerprint, json, clock);
    private final WarehouseRepository warehouses = mock(WarehouseRepository.class);
    private final WarehouseService warehouse = new WarehouseService(warehouses, writes, fingerprint, json, clock);
    private final LocationRepository locations = mock(LocationRepository.class);
    private final LocationService location = new LocationService(locations, warehouses, writes, fingerprint, json, clock);
    private final NumberingRuleRepository rules = mock(NumberingRuleRepository.class);
    private final IdentityMasterDataRepository identities = mock(IdentityMasterDataRepository.class);
    private final NumberingRuleService numbering = new NumberingRuleService(rules, identities, fingerprint, json, clock);
    private final UUID request = UUID.randomUUID();

    @Test
    void missingCatalogRowsAreNotFoundOnReadAndLockedUpdate() {
        for (Runnable read : List.<Runnable>of(() -> brand.get(1), () -> manufacturer.get(1),
                () -> warehouse.get(1), () -> numbering.get(1),
                () -> numbering.changeStatus(1, 2, 1, true, "reason", "key", request))) {
            assertThat(assertThrows(MasterDataOperationException.class, read::run).status()).isEqualTo(404);
        }
    }

    @Test
    void reservedCodeOnlyBelongsToExistingRow() {
        var manufacturerRow = mock(ManufacturerRow.class);
        when(manufacturerRow.id()).thenReturn(7L);
        when(manufacturers.findByCode(anyString())).thenReturn(manufacturerRow);
        var warehouseRow = mock(WarehouseRow.class);
        when(warehouseRow.id()).thenReturn(7L);
        when(warehouses.findByCode(anyString())).thenReturn(warehouseRow);
        var locationRow = mock(LocationRow.class);
        when(locationRow.id()).thenReturn(7L);
        when(locations.findByCode(anyString())).thenReturn(locationRow);
        for (Object catalog : List.of(manufacturer, warehouse, location)) {
            ReflectionTestUtils.invokeMethod(catalog, "assertCodeAvailable", "X", 7L);
            for (Long id : new Long[] {null, 8L}) {
                assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(catalog, "assertCodeAvailable", "X", id))
                        .isInstanceOf(MasterDataOperationException.class);
            }
        }
    }

    @Test
    void locationTypeAndDescriptionAreCheckedIndependently() {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(location, "requireType", (Object) null))
                .hasMessageContaining("Location type");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(location, "optional", "a".repeat(501)))
                .hasMessageContaining("Description");
        ReflectionTestUtils.invokeMethod(location, "assertWarehouseActive", (Object) null);
        verifyNoInteractions(warehouses);
    }

    @ParameterizedTest
    @CsvSource({"true,ACTIVE,ENABLED", "false,DISABLED,DISABLED"})
    void repeatedCatalogStateIsAConflict(boolean enable, String status, String suffix) {
        var maker = mock(ManufacturerRow.class);
        when(maker.status()).thenReturn(status);
        when(manufacturers.find(2)).thenReturn(maker);
        var label = mock(BrandRow.class);
        when(label.status()).thenReturn(status);
        when(brands.find(2)).thenReturn(label);
        var rule = mock(NumberingRuleRow.class);
        when(rule.mode()).thenReturn("CATEGORY_PREFIX");
        when(rule.status()).thenReturn(status);
        when(rules.findForUpdate(2)).thenReturn(rule);
        assertThat(assertThrows(MasterDataOperationException.class,
                () -> manufacturer.changeStatus(1, 2, 0, enable, "reason", "key", request)).code())
                .isEqualTo("MANUFACTURER_ALREADY_" + suffix);
        assertThat(assertThrows(MasterDataOperationException.class,
                () -> brand.changeStatus(1, 2, 0, enable, "reason", "key", request)).code())
                .isEqualTo("BRAND_ALREADY_" + suffix);
        assertThat(assertThrows(MasterDataOperationException.class,
                () -> numbering.changeStatus(1, 2, 0, enable, "reason", "key", request)).code())
                .isEqualTo("NUMBERING_RULE_ALREADY_" + suffix);
    }

    @Test
    void replaySkipsCatalogMutationAndNumberingLock() {
        var result = mock(Manufacturer.class);
        when(writes.replay(eq(1L), anyString(), eq("key"), isNull(), eq(Manufacturer.class)))
                .thenReturn(Optional.of(result));
        assertThat(manufacturer.update(1, 2, 1, new ManufacturerUpdateRequest(), "key", request)).isSameAs(result);
        assertThat(manufacturer.changeStatus(1, 2, 1, true, "reason", "key", request)).isSameAs(result);
        var row = mock(IdempotencyRow.class);
        when(fingerprint.of(any(String[].class))).thenReturn("same");
        when(row.payloadSha256()).thenReturn("same");
        when(row.responseBodyJson()).thenReturn("{\"id\":\"2\"}");
        when(identities.findIdempotency(1, "enableNumberingRule", "key", Instant.EPOCH)).thenReturn(row);
        assertThat(numbering.changeStatus(1, 2, 1, true, "reason", "key", request).getId()).isEqualTo("2");
        verifyNoInteractions(manufacturers, rules);
    }

    @Test
    void unknownReferencesNeverSelectAnArbitraryCatalog() {
        var db = mock(JdbcTemplate.class);
        var references = new RequisitionMasterDataPort(db);
        assertThatThrownBy(() -> references.current("unknown", 1, true)).isInstanceOf(IllegalArgumentException.class);
        var replacements = new FactoryReplacementCatalogPort(null, null, null, null);
        assertThatThrownBy(() -> replacements.references("unknown", 1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThat(references.current("employee", 1, false)).isNull();
        assertThat(references.current("employee", 1, true)).isNull();
        verify(db).query(contains("FOR UPDATE"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
    }

    @Test
    void noConfigurationRowPreventsNumberAllocation() {
        var mapper = mock(NumberingRuleMapper.class);
        when(mapper.lockConfiguration()).thenReturn(null);
        assertThatThrownBy(new NumberingRuleRepository(mapper)::requireConfigurationLock)
                .isInstanceOf(MasterDataOperationException.class);
        var allocation = new NumberAllocationService(rules, mock(NumberAllocationRepository.class), null, clock);
        var rule = mock(NumberingRuleRow.class);
        when(rule.mode()).thenReturn("CATEGORY_PREFIX");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(allocation, "numberPrefix", rule, 1L))
                .isInstanceOf(MasterDataOperationException.class);
    }

    @Test
    void categoryPrefixOnlyAppliesToConfiguredModeAndExcludesSelf() {
        var category = new AssetCategoryService(mock(AssetCategoryRepository.class), rules, writes,
                fingerprint, json, clock);
        var active = mock(NumberingRuleRow.class);
        when(rules.findActiveTarget("ASSET")).thenReturn(null, active);
        when(active.mode()).thenReturn("FIXED", "CATEGORY_PREFIX");
        for (int i = 0; i < 3; i++) {
            ReflectionTestUtils.invokeMethod(category, "validateActivePrefix", "OPS", 3L);
        }
        verify(rules).countActivePrefixOtherThan(3L, "OPS");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "bad prefix", "A/B"})
    void invalidConfiguredCategoryPrefixCannotBeAllocated(String prefix) {
        var repository = mock(NumberAllocationRepository.class);
        var allocation = new NumberAllocationService(rules, repository, null, clock);
        var rule = mock(NumberingRuleRow.class);
        when(rule.mode()).thenReturn("CATEGORY_PREFIX");
        when(repository.activeCategoryPrefix(1L)).thenReturn(prefix);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(allocation, "numberPrefix", rule, 1L))
                .isInstanceOf(MasterDataOperationException.class);
    }
}
