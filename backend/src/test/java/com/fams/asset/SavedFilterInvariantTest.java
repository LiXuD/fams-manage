package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.product.contract.model.AssetFilterCriteria;
import com.fams.product.contract.model.AssetSavedFilterCreateRequest;
import com.fams.product.contract.model.AssetSavedFilterUpdateRequest;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class SavedFilterInvariantTest {
    private final AssetRepository repository = mock(AssetRepository.class);
    private final AssetPreferenceService service = new AssetPreferenceService(
            repository, mock(AssetSecretCodec.class), new ObjectMapper(), Clock.systemUTC());
    private final AssetActorContext.Actor actor = new AssetActorContext.Actor(1, "user", false, false, "EMPLOYEE", "id");
    private final UUID key = UUID.randomUUID();

    @Test
    void malformedFilterAndExhaustedQuotaNeverInsertRows() {
        var criteria = new AssetFilterCriteria().name("资产");
        for (String name : new String[] {null, " ", "字".repeat(65)}) {
            reject("ASSET_SAVED_FILTER_INVALID", () -> create(name, criteria));
        }
        reject("ASSET_SAVED_FILTER_INVALID", () -> create("筛选", null));
        reject("ASSET_SAVED_FILTER_INVALID", () -> create("筛选", new AssetFilterCriteria()));
        when(repository.savedFilterCount(1)).thenReturn(20L);
        reject("ASSET_SAVED_FILTER_LIMIT_REACHED", () -> create("筛选", criteria));
        verify(repository, never()).insertSavedFilter(any());
    }

    @Test
    void updatesAndDeletesRequireOwnershipAndGuardedWrite() {
        var patch = new AssetSavedFilterUpdateRequest().name("个人筛选");
        reject("ASSET_NOT_FOUND", () -> update(patch));
        var row = mock(AssetSavedFilterRow.class);
        when(row.name()).thenReturn("原有筛选");
        when(row.criteriaJson()).thenReturn("{\"name\":\"设备\"}");
        when(row.version()).thenReturn(2L);
        when(repository.savedFilter(3, 1)).thenReturn(row);
        String stale = "ASSET_SAVED_FILTER_VERSION_CONFLICT";
        reject(stale, () -> update(patch));
        reject(stale, () -> service.delete(actor, 3, 1, "key", key));
        when(row.version()).thenReturn(1L);
        reject(stale, () -> update(patch));
        reject(stale, () -> update(new AssetSavedFilterUpdateRequest().criteria(new AssetFilterCriteria().name("设备"))));
        reject(stale, () -> service.delete(actor, 3, 1, "key", key));
    }

    private void update(AssetSavedFilterUpdateRequest patch) {
        service.update(actor, 3, 1, patch, "key", key);
    }

    private void create(String name, AssetFilterCriteria criteria) {
        service.create(actor, new AssetSavedFilterCreateRequest().name(name).criteria(criteria), "key", key);
    }

    private void reject(String code, Runnable action) {
        assertThat(assertThrows(AssetOperationException.class, action::run).code()).isEqualTo(code);
    }

    @Test
    void sameUpdateReplaysButDeleteWithChangedDigestConflicts() {
        var codec = mock(AssetSecretCodec.class);
        when(codec.hash(anyString())).thenReturn("digest");
        var filters = new AssetPreferenceService(repository, codec, new ObjectMapper(), Clock.systemUTC());
        when(repository.replay(eq(1L), eq("updateAssetSavedFilter"), eq("key"), any()))
                .thenReturn(new AssetReceiptRow("{\"id\":\"5\"}", "digest"));
        when(repository.replay(eq(1L), eq("deleteAssetSavedFilter"), eq("key"), any()))
                .thenReturn(new AssetReceiptRow("{}", "other"));
        assertThat(filters.update(actor, 5, 0, new AssetSavedFilterUpdateRequest(), "key", key).getId()).isEqualTo("5");
        reject("ASSET_SAVED_FILTER_IDEMPOTENCY_CONFLICT", () -> filters.delete(actor, 5, 0, "key", key));
        verify(repository, never()).savedFilter(5, 1);
    }
}
