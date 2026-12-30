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
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.AssetCategory;
import com.fams.product.contract.model.AssetCategoryUpdateRequest;
import com.fams.product.contract.model.CatalogReference;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class CategoryMissingAncestorTest {
    private final AssetCategoryRepository rows = mock(AssetCategoryRepository.class);
    private final NumberingRuleRepository rules = mock(NumberingRuleRepository.class);
    private final CatalogWrites writes = mock(CatalogWrites.class);
    private final AssetCategoryService service = new AssetCategoryService(rows, rules, writes,
            mock(MasterDataFingerprint.class), new ObjectMapper(), Clock.systemUTC());

    @Test
    void rejectedParentNeverChangesTheOriginalCategory() {
        var input = new AssetCategoryUpdateRequest().code("NEW").suggestedUnit("台");
        reject("MASTER_DATA_NOT_FOUND", () -> update(input));
        when(rows.findForUpdate(1)).thenReturn(row(1, null, "DISABLED"));
        reject("MASTER_DATA_INVALID", () -> update(input.parentCategory(new CatalogReference())));
        input.parentCategory(new CatalogReference("2", 1L));
        reject("ASSET_CATEGORY_PARENT_NOT_FOUND", () -> update(input));
        when(rows.findForUpdate(2)).thenReturn(row(2, 3L, "ACTIVE"));
        reject("ASSET_CATEGORY_PARENT_NOT_FOUND", () -> update(input));
        reject("ASSET_CATEGORY_PARENT_VERSION_CONFLICT", () -> update(input.parentCategory(new CatalogReference("2", 2L))));
        when(rows.findForUpdate(2)).thenReturn(row(2, null, "DISABLED"));
        reject("ASSET_CATEGORY_PARENT_DISABLED", () -> update(input.parentCategory(new CatalogReference("2", 1L))));
        verify(writes, never()).audit(anyLong(), any(), anyString(), anyLong(), any());
    }

    @Test
    void disabledAndEnabledStatusesCannotBeAppliedTwice() {
        when(rows.findForUpdate(1)).thenReturn(row(1, null, "DISABLED"));
        reject("ASSET_CATEGORY_ALREADY_DISABLED", () -> status(false));
        when(rows.findForUpdate(1)).thenReturn(row(1, null, "ACTIVE"));
        reject("ASSET_CATEGORY_ALREADY_ENABLED", () -> status(true));
    }

    @Test
    void completedRepliesNeverAcquireCatalogLocks() {
        var category = mock(AssetCategory.class);
        when(writes.replay(eq(5L), anyString(), eq("key"), any(), eq(AssetCategory.class)))
                .thenReturn(Optional.of(category));
        assertThat(update(new AssetCategoryUpdateRequest())).isSameAs(category);
        assertThat(status(false)).isSameAs(category);
        verify(rows, never()).findForUpdate(anyLong());
        verify(rules, never()).requireConfigurationLock();
    }

    private AssetCategoryRow row(long id, Long parent, String status) {
        return new AssetCategoryRow(id, "A", "分类", parent, 1L, "ACTIVE", "", "台", "AC", "[]", status, 1);
    }

    private AssetCategory update(AssetCategoryUpdateRequest input) {
        return service.update(5, 1, 1, input, false, "key", UUID.randomUUID());
    }

    private AssetCategory status(boolean enabled) {
        return service.changeStatus(5, 1, 1, enabled, "状态变更", "key", UUID.randomUUID());
    }

    private void reject(String code, Runnable action) {
        assertThat(assertThrows(MasterDataOperationException.class, action::run).code()).isEqualTo(code);
    }
}
