package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext.Actor;
import com.fams.product.contract.model.AssetTagBatchPrintRequest;
import com.fams.product.contract.model.AssetUpdateRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AssetTagConcurrencyTest {
    private final AssetRepository repository = mock(AssetRepository.class);
    private final AssetSecretCodec codec = mock(AssetSecretCodec.class);
    private final AssetService service = new AssetService(repository, null, codec, new ObjectMapper(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), "test");
    private final Actor actor = new Actor(4, "warehouse", true, false, "WAREHOUSE_OPERATOR", "req");
    private final AssetLedgerRow asset = mock(AssetLedgerRow.class);

    @BeforeEach
    void published() {
        when(repository.find(1)).thenReturn(asset);
        when(repository.lock(1)).thenReturn(asset);
        when(asset.cardStage()).thenReturn("ACTIVE");
        when(asset.lifecycleStatus()).thenReturn("IN_USE");
        when(codec.hash(anyString())).thenReturn("digest");
    }

    @Test
    void unavailableTagDoesNotRevealOldToken() {
        reject(() -> service.tag(actor, 1), "ASSET_NOT_FOUND");
        reject(() -> service.replaceTag(actor, 1, 0, "damaged", "k"), "ASSET_NOT_FOUND");
        reject(() -> service.confirmTagPlacement(actor, 1, 0, "token", "k"), "ASSET_TAG_NOT_CURRENT");
        verify(codec, never()).token();
    }

    @ParameterizedTest
    @ValueSource(strings = {"WAITING_INBOUND", "SCRAPPED"})
    void ineligibleLifecycleCannotConfirmPlacement(String state) {
        when(asset.lifecycleStatus()).thenReturn(state);
        reject(() -> service.confirmTagPlacement(actor, 1, 0, "token", "k"), "ASSET_TAG_NOT_ELIGIBLE");
        verify(repository, never()).tag(1);
    }

    @Test
    void staleTagPreventsAssetTouchAndStaleAssetPreventsSuccess() {
        var issued = LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);
        when(repository.tag(1)).thenReturn(new AssetTagRow("old", new byte[]{1}, 3, issued));
        when(codec.token()).thenReturn("replacement");
        when(codec.encrypt("replacement")).thenReturn(new byte[]{2});
        when(repository.rotateTag(eq(1L), eq(3L), any(byte[].class), eq("digest"), eq(Instant.EPOCH)))
                .thenReturn(0, 1);
        reject(() -> service.replaceTag(actor, 1, 0, "broken", "k"), "ASSET_VERSION_CONFLICT");
        verify(repository, never()).touch(anyLong(), anyLong(), anyLong(), any());
        reject(() -> service.replaceTag(actor, 1, 0, "broken", "k"), "ASSET_VERSION_CONFLICT");
        verify(repository).touch(1, 0, 4, Instant.EPOCH);
    }

    @Test
    void receiptReplayDoesNotRotateOrReopenCards() {
        when(repository.replay(eq(4L), anyString(), eq("k"), eq(Instant.EPOCH)))
                .thenReturn(new AssetReceiptRow("{}", "digest"));
        assertThat(service.cancel(actor, 1, 0, "cancel", "k")).isNotNull();
        assertThat(service.update(actor, 1, 0, new AssetUpdateRequest(), "k")).isNotNull();
        assertThat(service.copy(actor, 1, 0, 1, "copy", "k")).isNotNull();
        assertThat(service.batchPrint(actor, new AssetTagBatchPrintRequest(), "k")).isNotNull();
        verify(repository, never()).lock(anyLong());
        verify(codec, never()).token();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 101})
    void invalidCopyQuantityDoesNotLockSource(int quantity) {
        reject(() -> service.copy(actor, 1, 0, quantity, "copy", "k"), "ASSET_COPY_QUANTITY_INVALID");
        verify(repository, never()).lock(anyLong());
    }

    @Test
    void cancellationChecksVisibilityBeforeOwnershipAndRequiresOneUpdatedRow() {
        when(asset.cardStage()).thenReturn("CANCELLED", "CANCELLED");
        when(asset.creatorAccountId()).thenReturn(8L);
        reject(() -> service.cancel(actor, 1, 0, "cancel", "k"), "ASSET_NOT_FOUND");
        when(asset.cardStage()).thenReturn("DRAFT");
        when(asset.creatorAccountId()).thenReturn(4L);
        reject(() -> service.cancel(actor, 1, 0, "cancel", "k"), "ASSET_VERSION_CONFLICT");
        verify(repository).cancel(1, 0, "cancel", 4, Instant.EPOCH);
    }

    private void reject(Executable command, String expected) {
        assertThat(assertThrows(AssetOperationException.class, command).code()).isEqualTo(expected);
    }

    @Test
    void missingOrInactiveCardCannotPrintOrConfirm() {
        when(asset.cardStage()).thenReturn("DRAFT");
        when(asset.creatorAccountId()).thenReturn(4L);
        reject(() -> service.confirmTagPlacement(actor, 1, 0, "token", "k"), "ASSET_TAG_NOT_ELIGIBLE");
        reject(() -> ReflectionTestUtils.invokeMethod(service, "createPrintJob", 4L, List.of(asset), "REPRINT"),
                "ASSET_NOT_FOUND");
        reject(() -> service.cancel(actor, 2, 0, "cancel", "k"), "ASSET_NOT_FOUND");
    }

    @Test
    void unknownKindsAndNonTextFiltersAreRejected() {
        for (String method : List.of("refRow", "refViewRow")) {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, method, 1L, "unknown"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        reject(() -> ReflectionTestUtils.invokeMethod(service, "filterTerm",
                AssetSearchRequest.Field.WAREHOUSE, "7"), "ASSET_FILTER_INVALID");
        for (String method : List.of("employeeReference", "organizationReference")) {
            Object missing = ReflectionTestUtils.invokeMethod(service, method, null, null);
            assertThat(missing).isNull();
        }
    }

    @Test
    void replacementSerialCannotBeOverwritten() {
        when(repository.factoryReplacement(1)).thenReturn(1L);
        when(asset.serialNumber()).thenReturn("old");
        var patch = new AssetUpdateRequest().serialNumber("new");
        reject(() -> service.update(actor, 1, 0, patch, "k"), "ASSET_REPLACEMENT_ORIGIN_IMMUTABLE");
    }

    @Test
    void unchangedReplacementSerialStillNeedsSuccessfulConditionalUpdate() {
        when(repository.factoryReplacement(1)).thenReturn(1L);
        when(asset.serialNumber()).thenReturn("existing");
        when(asset.plannedInboundLocationId()).thenReturn(null);
        when(asset.plannedInboundWarehouseId()).thenReturn(null);
        var patch = new AssetUpdateRequest().serialNumber("existing");
        reject(() -> service.update(actor, 1, 0, patch, "k"), "ASSET_VERSION_CONFLICT");
        verify(repository).update(any(AssetWrite.Correction.class));
    }

    @Test
    void immutableReplacementOriginStillAllowsAnUnrelatedPatch() {
        when(repository.factoryReplacement(1)).thenReturn(1L);
        when(asset.plannedInboundLocationId()).thenReturn(null);
        var input = new AssetUpdateRequest().name("新名称");
        reject(() -> service.update(actor, 1, 0, input, "key"), "ASSET_VERSION_CONFLICT");
        verify(repository).update(any(AssetWrite.Correction.class));
    }
}
