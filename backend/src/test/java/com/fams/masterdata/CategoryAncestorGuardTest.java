package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.AssetCategoryUpdateRequest;
import com.fams.product.contract.model.CatalogReference;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class CategoryAncestorGuardTest {
    private final AssetCategoryRepository repository = mock(AssetCategoryRepository.class);
    private final AssetCategoryService service = new AssetCategoryService(repository,
            mock(NumberingRuleRepository.class), mock(CatalogWrites.class), mock(MasterDataFingerprint.class),
            new ObjectMapper(), Clock.systemUTC());

    @Test
    void indirectLoopAboveChildStopsBeforeRepeatedLookup() {
        when(repository.findForUpdate(1)).thenReturn(row(1, 2L, "DISABLED"));
        when(repository.findForUpdate(2)).thenReturn(row(2, 3L, "ACTIVE"))
                .thenThrow(new AssertionError("cycle revisited a locked ancestor"));
        when(repository.findForUpdate(3)).thenReturn(row(3, 2L, "ACTIVE"));
        reject("ASSET_CATEGORY_CYCLE", this::enable);
    }

    @Test
    void updateDetectsParentLoopNotContainingEditedCategory() {
        when(repository.findForUpdate(1)).thenReturn(row(1, null, "DISABLED"));
        when(repository.findForUpdate(2)).thenReturn(row(2, 3L, "ACTIVE"));
        when(repository.findForUpdate(3)).thenReturn(row(3, 2L, "ACTIVE"))
                .thenThrow(new AssertionError("parent chain did not terminate"));
        var change = new AssetCategoryUpdateRequest().parentCategory(new CatalogReference("2", 1L));
        reject("ASSET_CATEGORY_CYCLE", () -> service.update(5, 1, 1, change, false, "key", UUID.randomUUID()));
    }

    @Test
    void missingOrInactiveAncestorIsNotACycle() {
        when(repository.findForUpdate(1)).thenReturn(row(1, 2L, "DISABLED"));
        reject("ASSET_CATEGORY_PARENT_DISABLED", this::enable);
        when(repository.findForUpdate(2)).thenReturn(row(2, null, "DISABLED"));
        reject("ASSET_CATEGORY_PARENT_DISABLED", this::enable);
    }

    @Test
    void createWithoutChildIdStillDetectsHistoricalCycles() {
        var reads = new java.util.ArrayList<Long>();
        reject("ASSET_CATEGORY_CYCLE", () -> CatalogRules.walkAncestors(2L, null, id -> {
            if (reads.size() == 2) {
                throw new AssertionError("repeated ancestor");
            }
            reads.add(id);
            return id == 2 ? 3L : 2L;
        }, "ASSET_CATEGORY_CYCLE", "cycle"));
        assertThat(reads).containsExactly(2L, 3L);
        verify(repository, never()).findForUpdate(anyLong());
    }

    private void enable() {
        service.changeStatus(5, 1, 1, true, "复核", "key", UUID.randomUUID());
    }

    private AssetCategoryRow row(long id, Long parent, String status) {
        return new AssetCategoryRow(id, "C", "设备", parent, 1L, "ACTIVE", null, null, null, "[]", status, 1);
    }

    private void reject(String code, Runnable operation) {
        var failure = assertThrows(MasterDataOperationException.class, operation::run);
        assertThat(failure.status()).isEqualTo(409);
        assertThat(failure.code()).isEqualTo(code);
    }
}
