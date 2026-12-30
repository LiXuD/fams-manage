package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.product.contract.model.AssetUpdateRequest;
import com.fams.product.contract.model.CatalogReference;
import com.fams.product.contract.model.OrganizationReference;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AssetCardConstraintTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AssetRepository repository = mock(AssetRepository.class);
    private final AssetService service = new AssetService(repository, null, null, json, Clock.systemUTC(), "test");
    private final AssetLedgerRow row = mock(AssetLedgerRow.class);
    private final AssetActorContext.Actor actor = new AssetActorContext.Actor(3, "operator", true, false, "role", "id");

    @Test
    void replacementOriginAndRegisteredSerialAreImmutable() {
        when(repository.factoryReplacement(1)).thenReturn(1L);
        when(row.cardStage()).thenReturn("ACTIVE");
        when(row.serialNumber()).thenReturn("S01");
        reject(new AssetUpdateRequest().source("other"), "ASSET_REPLACEMENT_ORIGIN_IMMUTABLE");
        reject(new AssetUpdateRequest().serialNumber("S02"), "ASSET_REPLACEMENT_ORIGIN_IMMUTABLE");
        assertThatCode(() -> validate(new AssetUpdateRequest().source("FACTORY_REPLACEMENT")
                .serialNumber(" S01 "))).doesNotThrowAnyException();
    }

    @Test
    void activeIdentityAndCustodyRequireFormalWorkflow() {
        when(row.cardStage()).thenReturn("ACTIVE");
        String code = "ASSET_FIELD_NOT_EDITABLE";
        reject(new AssetUpdateRequest().category(new CatalogReference()), code);
        reject(new AssetUpdateRequest().organization(new OrganizationReference()), code);
        reject(new AssetUpdateRequest().plannedInboundWarehouse(new CatalogReference()), code);
        reject(new AssetUpdateRequest().plannedInboundLocation(new CatalogReference()), code);
    }

    @Test
    void draftOwnershipIsNotDisclosedAndClosedStagesRejectEdits() {
        when(row.cardStage()).thenReturn("PENDING_INBOUND", "CANCELLED", "DRAFT");
        reject(new AssetUpdateRequest(), "ASSET_PENDING_INBOUND");
        reject(new AssetUpdateRequest(), "ASSET_NOT_DRAFT");
        reject(new AssetUpdateRequest(), "ASSET_NOT_FOUND");
    }

    private void reject(AssetUpdateRequest input, String code) {
        assertThat(assertThrows(AssetOperationException.class, () -> validate(input)).code()).isEqualTo(code);
    }

    private void validate(AssetUpdateRequest input) {
        ReflectionTestUtils.invokeMethod(service, "requireEditableCard", 1L, input, row, actor);
    }

    @Test
    void extensionValuesAreNotCoercedAcrossTypes() {
        extension("TEXT", "abc", true);
        extension("TEXT", 1, false);
        extension("NUMBER", 1, true);
        extension("NUMBER", "1", false);
        extension("BOOLEAN", false, true);
        extension("BOOLEAN", "true", false);
        extension("DATE", "2026-01-01", true);
        extension("DATE", "20260101", false);
        extension("DATE", 20260101, false);
        extension("OTHER", "x", false);
    }

    private void extension(String type, Object value, boolean valid) {
        var definition = json.createObjectNode().put("type", type);
        var field = Map.entry("attribute", value);
        Runnable check = () -> ReflectionTestUtils.invokeMethod(AssetService.class, "requireExtensionType",
                definition, field);
        if (valid) {
            assertThatCode(check::run).doesNotThrowAnyException();
        } else {
            assertThat(assertThrows(AssetOperationException.class, check::run).code())
                    .isEqualTo("ASSET_EXTENSION_INVALID");
        }
    }
}
