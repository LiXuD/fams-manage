package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.Brand;
import com.fams.product.contract.model.BrandUpdateRequest;
import com.fams.product.contract.model.CatalogReference;
import com.fams.product.contract.model.NumberingMode;
import com.fams.product.contract.model.NumberingRuleUpdateRequest;
import com.fams.product.contract.model.NumberingTarget;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class CatalogWriteConflictTest {
    private final BrandRepository brands = mock(BrandRepository.class);
    private final ManufacturerRepository manufacturers = mock(ManufacturerRepository.class);
    private final CatalogWrites writes = mock(CatalogWrites.class);
    private final MasterDataFingerprint fingerprint = mock(MasterDataFingerprint.class);
    private final NumberingRuleRepository rules = mock(NumberingRuleRepository.class);
    private final IdentityMasterDataRepository identities = mock(IdentityMasterDataRepository.class);
    private final UUID request = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private final BrandService brand = new BrandService(brands, manufacturers, writes, fingerprint, new ObjectMapper(), clock);
    private final NumberingRuleService numbering =
            new NumberingRuleService(rules, identities, fingerprint, new ObjectMapper(), clock);

    @Test
    void partialBrandPatchPreservesUnspecifiedFieldsAndChecksWriteCount() {
        when(brands.find(1)).thenReturn(brandRow(1, "ACTIVE"));
        reject("MASTER_DATA_WRITE_CONFLICT", () -> update(new BrandUpdateRequest()));
        verify(brands).update(1, 2, "A", "A", "旧品牌", 3L, "说明", 4, Instant.EPOCH);
        var input = new BrandUpdateRequest().code(" b ").name(" 新品牌 ").description("新说明")
                .defaultManufacturer(new CatalogReference("5", 1L));
        when(manufacturers.find(5)).thenReturn(new ManufacturerRow(5, "M", "厂家", "", "ACTIVE", 1));
        reject("MASTER_DATA_WRITE_CONFLICT", () -> update(input));
        verify(brands).update(1, 2, "b", "B", "新品牌", 5L, "新说明", 4, Instant.EPOCH);
        verify(writes, never()).audit(anyLong(), any(), anyString(), anyLong(), any());
    }

    @Test
    void brandCannotUseStaleDisabledOrMissingManufacturer() {
        when(brands.find(1)).thenReturn(brandRow(1, "ACTIVE"));
        var input = new BrandUpdateRequest().defaultManufacturer(new CatalogReference("5", 1L));
        reject("BRAND_DEFAULT_MANUFACTURER_NOT_FOUND", () -> update(input));
        when(manufacturers.find(5)).thenReturn(new ManufacturerRow(5, "M", "厂家", "", "DISABLED", 1));
        reject("BRAND_DEFAULT_MANUFACTURER_DISABLED", () -> update(input));
        reject("BRAND_DEFAULT_MANUFACTURER_VERSION_CONFLICT",
                () -> update(input.defaultManufacturer(new CatalogReference("5", null))));
        reject("MASTER_DATA_INVALID", () -> update(input.defaultManufacturer(new CatalogReference())));
        when(brands.findByCode("A")).thenReturn(brandRow(9, "ACTIVE"));
        reject("BRAND_CODE_CONFLICT", () -> update(new BrandUpdateRequest()));
    }

    @Test
    void replayedBrandOperationsCannotRepeatWrites() {
        var prior = mock(Brand.class);
        when(writes.replay(eq(4L), anyString(), eq("key"), any(), eq(Brand.class))).thenReturn(Optional.of(prior));
        assertThat(update(new BrandUpdateRequest())).isSameAs(prior);
        assertThat(brand.changeStatus(4, 1, 2, false, "说明", "key", request)).isSameAs(prior);
        verifyNoInteractions(brands);
    }

    @Test
    void activeTargetMustRemainUniqueAndOmittedPrefixMustBePreserved() {
        when(rules.findForUpdate(1)).thenReturn(rule("ACTIVE"));
        when(rules.findActiveTarget("ASSET")).thenReturn(rule("ACTIVE"));
        reject("MASTER_DATA_WRITE_CONFLICT", () -> updateRule(new NumberingRuleUpdateRequest()));
        verify(rules).update(1, 2, "ASSET", "ENTERPRISE", "FA", "NONE", 4, 4, Instant.EPOCH);
        when(rules.findActiveTarget("INBOUND_RECEIPT")).thenReturn(
                new NumberingRuleRow(2, "R", "INBOUND_RECEIPT", "ENTERPRISE", "IN", "NONE", 3, "ACTIVE", 1));
        var changed = new NumberingRuleUpdateRequest().target(NumberingTarget.INBOUND_RECEIPT)
                .mode(NumberingMode.ENTERPRISE).fixedPrefix("NEW");
        reject("NUMBERING_RULE_TARGET_CONFLICT", () -> updateRule(changed));
        when(rules.findForUpdate(1)).thenReturn(rule("DISABLED"));
        reject("MASTER_DATA_WRITE_CONFLICT", () -> updateRule(changed));
        verify(rules).update(1, 2, "INBOUND_RECEIPT", "ENTERPRISE", "NEW", "NONE", 4, 4, Instant.EPOCH);
    }

    @Test
    void categoryModeForbidsFixedPrefixesAndReplaysRespectPayload() {
        when(rules.findForUpdate(1)).thenReturn(rule("ACTIVE"));
        var input = new NumberingRuleUpdateRequest().mode(NumberingMode.CATEGORY_PREFIX).fixedPrefix("FA");
        reject("NUMBERING_RULE_FIXED_PREFIX_NOT_ALLOWED", () -> updateRule(input));
        when(rules.activeCategoryPrefixes()).thenReturn(List.of("FA"));
        reject("MASTER_DATA_WRITE_CONFLICT", () -> updateRule(input.fixedPrefix(null)));
        when(fingerprint.of(any(String[].class))).thenReturn("request");
        when(identities.findIdempotency(4, "updateNumberingRule", "key", Instant.EPOCH))
                .thenReturn(new IdempotencyRow("other", "{}"), new IdempotencyRow("request", "{\"id\":\"1\"}"));
        reject("MASTER_DATA_IDEMPOTENCY_CONFLICT", () -> updateRule(input));
        assertThat(updateRule(input).getId()).isEqualTo("1");
    }

    private BrandRow brandRow(long id, String status) {
        return new BrandRow(id, "A", "旧品牌", "说明", 3L, 0L, "ACTIVE", status, 2);
    }

    private NumberingRuleRow rule(String status) {
        return new NumberingRuleRow(1, "R", "ASSET", "ENTERPRISE", "FA", "NONE", 4, status, 2);
    }

    private Brand update(BrandUpdateRequest input) {
        return brand.update(4, 1, 2, input, "key", request);
    }

    private com.fams.product.contract.model.NumberingRule updateRule(NumberingRuleUpdateRequest input) {
        return numbering.update(4, 1, 2, input, "key", request);
    }

    private void reject(String code, Runnable action) {
        assertThat(assertThrows(MasterDataOperationException.class, action::run).code()).isEqualTo(code);
    }
}
