package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.AssetCategoryCreateRequest;
import com.fams.product.contract.model.AssetCategoryUpdateRequest;
import com.fams.product.contract.model.CatalogReference;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

class CategoryNumberingBoundaryTest {
    private final AssetCategoryRepository categories = mock(AssetCategoryRepository.class);
    private final NumberingRuleRepository rules = mock(NumberingRuleRepository.class);
    private final AssetCategoryService service = new AssetCategoryService(categories, rules, mock(CatalogWrites.class),
            mock(MasterDataFingerprint.class), new ObjectMapper(), Clock.systemUTC());
    private final UUID request = UUID.randomUUID();

    @Test
    void activeCategoryPrefixMustBeValidAndUniqueAcrossOtherCategories() {
        var active = new NumberingRuleRow(1, "A", "ASSET", "CATEGORY_PREFIX", null, "NONE", 4, "ACTIVE", 1);
        when(rules.findActiveTarget("ASSET")).thenReturn(active);
        reject(() -> create(null), "NUMBERING_CATEGORY_PREFIX_MISSING");
        reject(() -> create("bad prefix"), "NUMBERING_CATEGORY_PREFIX_MISSING");
        when(rules.countActivePrefixOtherThan(-1L, "OPS")).thenReturn(1);
        reject(() -> create("OPS"), "NUMBERING_CATEGORY_PREFIX_CONFLICT");
        when(categories.findForUpdate(4)).thenReturn(row(4));
        when(rules.countActivePrefixOtherThan(4L, "OPS")).thenReturn(1);
        var edit = new AssetCategoryUpdateRequest();
        edit.setNumberingPrefix("OPS");
        reject(() -> update(edit), "NUMBERING_CATEGORY_PREFIX_CONFLICT");
        verify(rules).countActivePrefixOtherThan(4L, "OPS");
    }

    @Test
    void optionalDescriptionLengthAndCodeCollisionAreCheckedWithoutNumberingRule() {
        when(categories.findForUpdate(4)).thenReturn(row(4));
        var edit = new AssetCategoryUpdateRequest();
        edit.setDescription("a".repeat(501));
        reject(() -> update(edit), "MASTER_DATA_INVALID");
        edit.setDescription("a".repeat(500));
        edit.setCode(" b ");
        when(categories.findByCode("B")).thenReturn(row(5));
        reject(() -> update(edit), "ASSET_CATEGORY_CODE_CONFLICT");
    }

    private AssetCategoryRow row(long id) {
        return new AssetCategoryRow(id, id == 4 ? "A" : "B", "设备", null, null, null, null, null,
                "OLD", null, "ACTIVE", 1);
    }

    private void update(AssetCategoryUpdateRequest edit) {
        service.update(7, 4, 1, edit, false, "k", request);
    }

    private void create(String prefix) {
        var input = new AssetCategoryCreateRequest();
        input.setCode("A");
        input.setName("设备");
        input.setNumberingPrefix(prefix);
        service.create(7, input, "k", request);
    }

    private void reject(Executable command, String code) {
        assertThat(assertThrows(MasterDataOperationException.class, command).code()).isEqualTo(code);
    }

    @Test
    void suppliedParentRequiresCurrentVersion() {
        when(categories.findForUpdate(4)).thenReturn(row(4));
        when(categories.findForUpdate(5)).thenReturn(row(5));
        for (Long version : new Long[] {null, 2L}) {
            var edit = new AssetCategoryUpdateRequest().parentCategory(new CatalogReference("5", version));
            reject(() -> update(edit), "ASSET_CATEGORY_PARENT_VERSION_CONFLICT");
        }
        var edit = new AssetCategoryUpdateRequest().parentCategory(new CatalogReference("5", 1L));
        reject(() -> update(edit), "MASTER_DATA_WRITE_CONFLICT");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void changingCategoryStateRetainsTemplate(boolean enable) {
        var old = mock(AssetCategoryRow.class);
        when(old.version()).thenReturn(1L);
        when(old.status()).thenReturn(enable ? "DISABLED" : "ACTIVE");
        when(old.parentId()).thenReturn(null);
        when(categories.findForUpdate(4)).thenReturn(old);
        String state = enable ? "ACTIVE" : "DISABLED";
        when(categories.changeStatus(eq(4L), eq(1L), eq(state), eq(7L), any())).thenReturn(1);
        when(categories.find(4)).thenReturn(new AssetCategoryRow(4, "A", "设备", null, null,
                null, null, null, "OPS", "[]", state, 2));
        var result = service.changeStatus(7, 4, 1, enable, "复核", "key", request);
        assertThat(result.getStatus().name()).isEqualTo(state);
        assertThat(result.getExtensionFieldTemplate()).isEmpty();
    }

    @Test
    void historicalCategoryWithoutTemplateRemainsReadable() {
        when(categories.find(4)).thenReturn(row(4));
        assertThat(service.get(4).getId()).isEqualTo("4");
    }
}
