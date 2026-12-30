package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.masterdata.AssetMasterDataPort;
import com.fams.product.contract.model.AssetCreateRequest;
import com.fams.product.contract.model.AssetTagBatchPrintRequest;
import com.fams.product.contract.model.AssetTagPrintSelection;
import com.fams.product.contract.model.AssetUpdateRequest;
import com.fams.product.contract.model.AttachmentReference;
import com.fams.product.contract.model.CatalogReference;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AssetRequestShapeTest {
    private final AssetRepository repository = mock(AssetRepository.class);
    private final AssetMasterDataPort master = mock(AssetMasterDataPort.class);
    private final AssetSecretCodec codec = mock(AssetSecretCodec.class);
    private final AssetService service = new AssetService(repository, master, codec, new ObjectMapper(),
            Clock.systemUTC(), "test");
    private final AssetActorContext.Actor actor = new AssetActorContext.Actor(1, "operator", true, false, "role", "id");

    @Test
    void skipAbsentParametersAndRejectInvalidPageBeforeQuery() {
        var raw = new LinkedHashMap<String, String>();
        raw.put("page", "1");
        raw.put("pageSize", "20");
        raw.put("name", " ");
        raw.put("serialNumber", null);
        raw.put("assetCode", "A01");
        var query = AssetSearchRequest.fromParameters(raw);
        assertThat(query.criteria()).hasSize(1);
        reject("ASSET_FILTER_INVALID", () -> service.list(actor, 0, 20, query));
        reject("ASSET_FILTER_INVALID", () -> service.list(actor, 1, 0, query));
        reject("ASSET_FILTER_INVALID", () -> service.list(actor, 1, 201, query));
        reject("ASSET_NOT_FOUND", () -> service.resolve(actor, null));
        reject("ASSET_NOT_FOUND", () -> service.resolve(actor, "invalid"));
        verifyNoInteractions(repository);
    }

    @Test
    void batchPrintRequiresOneToOneHundredCards() {
        var input = new AssetTagBatchPrintRequest();
        reject("ASSET_TAG_BATCH_INVALID", () -> service.batchPrint(actor, input.assets(null), "key"));
        reject("ASSET_TAG_BATCH_INVALID", () -> service.batchPrint(actor, input.assets(List.of()), "key"));
        var excessive = Collections.nCopies(101, new AssetTagPrintSelection());
        reject("ASSET_TAG_BATCH_INVALID", () -> service.batchPrint(actor, input.assets(excessive), "key"));
        verify(repository, never()).lock(1);
    }

    @Test
    void draftAndPatchDoNotAcceptEmbeddedAttachments() {
        when(master.currentZone()).thenReturn(ZoneOffset.UTC);
        var create = new AssetCreateRequest().name("设备").serialNumber(" ");
        assertThat(draft(create.extensionValues(null)).card().serialNormalized).isNull();
        assertThat(draft(create.extensionValues(Map.of())).card().extensionJson).isNull();
        var attachments = List.of(new AttachmentReference());
        reject("ASSET_ATTACHMENT_UNAVAILABLE", () -> draft(create.attachments(attachments)));
        var patch = new AssetUpdateRequest().attachments(attachments);
        reject("ASSET_ATTACHMENT_UNAVAILABLE", () -> apply(patch));
        patch.attachments(List.of()).serialNumber(" ");
        assertThat(apply(patch).serialNormalized).isNull();
        patch.attachments(null).serialNumber(" s01 ").extensionValues(Map.of("a", "value"));
        when(repository.categoryTemplate(2L)).thenReturn("[{\"key\":\"a\",\"type\":\"TEXT\"}]");
        assertThat(apply(patch).serialNormalized).isEqualTo("S01");
    }

    @Test
    void boundedCardTextAndReferencesCannotBeSilentlyTruncated() {
        for (String name : new String[] {null, " ", "字".repeat(257)}) {
            reject("ASSET_NAME_REQUIRED", () -> draft(new AssetCreateRequest().name(name)));
        }
        reject("ASSET_FIELD_INVALID", () -> draft(new AssetCreateRequest().name("设备").model("a".repeat(129))));
        var active = new AssetLockedReference(1, "ACTIVE", 3L);
        when(repository.location(4L)).thenReturn(active);
        reject("ASSET_MASTER_DATA_DISABLED", () -> location(null, 4L));
        reject("ASSET_MASTER_DATA_DISABLED", () -> location(3L, 5L));
        reject("ASSET_MASTER_DATA_DISABLED", () -> location(9L, 4L));
        assertThatCode(() -> location(3L, 4L)).doesNotThrowAnyException();
        reject("ASSET_MASTER_DATA_DISABLED", () -> check(null, 1L));
        reject("ASSET_MASTER_DATA_DISABLED", () -> check(new AssetLockedReference(1, "DISABLED", 3L), 1L));
        reject("ASSET_REFERENCE_VERSION_CONFLICT", () -> check(active, 2L));
        assertThat(reference(null, active)).isNull();
        assertThat(reference(1L, null)).isNull();
        assertThat(reference(1L, active).getVersion()).isEqualTo(1L);
    }

    private CatalogReference reference(Long id, AssetLockedReference reference) {
        return ReflectionTestUtils.invokeMethod(service, "reference", id, reference);
    }

    private void check(AssetLockedReference reference, Long version) {
        ReflectionTestUtils.invokeMethod(service, "assertReference", reference, version);
    }

    private void location(Long warehouse, Long location) {
        ReflectionTestUtils.invokeMethod(service, "validatePlannedLocation", warehouse, location);
    }

    private AssetWrite.Draft draft(AssetCreateRequest request) {
        return ReflectionTestUtils.invokeMethod(service, "draftValues", actor, request, null);
    }

    private AssetWrite.Card apply(AssetUpdateRequest input) {
        var row = mock(AssetLedgerRow.class);
        when(row.categoryId()).thenReturn(2L);
        return ReflectionTestUtils.invokeMethod(service, "applyCardUpdates", row, input);
    }

    private void reject(String code, Runnable action) {
        assertThat(assertThrows(AssetOperationException.class, action::run).code()).isEqualTo(code);
    }

    @Test
    void omittedAttachmentsAndEmptyPatchDoNotCreateExtensionPayloads() {
        when(master.currentZone()).thenReturn(ZoneOffset.UTC);
        assertThat(draft(new AssetCreateRequest("设备").attachments(null)).card().name).isEqualTo("设备");
        assertThat(draft(new AssetCreateRequest("设备").attachments(List.of())).card().name).isEqualTo("设备");
        assertThat(apply(new AssetUpdateRequest().extensionValues(null)).extensionJson).isNull();
        assertThat(apply(new AssetUpdateRequest().extensionValues(Map.of())).extensionJson).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void copyUsesOneDistinctReservationPerCard(int quantity) {
        var copies = spy(service);
        var source = mock(AssetLedgerRow.class);
        when(source.name()).thenReturn("设备");
        when(source.categoryId()).thenReturn(null);
        when(source.brandId()).thenReturn(null);
        when(source.manufacturerId()).thenReturn(null);
        when(repository.lock(1)).thenReturn(source);
        when(master.currentZone()).thenReturn(ZoneOffset.UTC);
        var codes = java.util.stream.LongStream.rangeClosed(1, quantity)
                .mapToObj(i -> new AssetMasterDataPort.AllocatedAssetCode(i, "A" + i)).toList();
        when(master.reserveAssetCodes(null, quantity)).thenReturn(codes);
        for (var code : codes) {
            long id = code.reservationId() + 1;
            when(repository.insert(eq(code.code()), any())).thenReturn(id);
            var asset = new com.fams.product.contract.model.Asset().id(Long.toString(id));
            doReturn(asset).when(copies).get(actor, id);
        }
        var result = copies.copy(actor, 1, 0, quantity, "现场复制", "key");
        assertThat(result.getAssets()).hasSize(quantity);
        for (var code : codes) {
            verify(master).markUsed(code.reservationId());
        }
    }
}
