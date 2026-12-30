package com.fams.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetHandoverPort;
import com.fams.asset.AssetTransferPort;
import com.fams.auth.RequisitionActorContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class TransferWireBoundaryTest {
    @Test
    void preserveTextIdsNullReferencesAndNonObjectLegacyTargets() {
        var json = new ObjectMapper();
        String raw = "{\"locationId\":9007199254740993,\"employeeId\":\"2\",\"warehouseId\":null}";
        JsonNode target = ReflectionTestUtils.invokeMethod(TransferViews.class, "wireTarget", json, raw);
        assertThat(target.path("locationId").isString()).isTrue();
        assertThat(target.path("locationId").asText()).isEqualTo("9007199254740993");
        assertThat(target.path("employeeId").asText()).isEqualTo("2");
        assertThat(target.path("warehouseId").isNull()).isTrue();
        JsonNode legacy = ReflectionTestUtils.invokeMethod(TransferViews.class, "wireTarget", json, "[]");
        assertThat(legacy.isArray()).isTrue();
        var source = mock(AssetTransferPort.Snapshot.class);
        when(source.departmentResponsibleEmployeeId()).thenReturn(7L);
        assertThat(TransferViews.sourceView(source).departmentResponsibleEmployeeId()).isEqualTo("7");
        assertThatThrownBy(() -> TransferViews.catalogChoice("other", null)).hasMessage("TRANSFER_CATALOG_NOT_FOUND");
    }

    @Test
    void missingHeaderAndInvalidInventoryDetailCannotBeUsedAsSources() {
        var db = mock(JdbcTemplate.class);
        var transfers = mock(TransferService.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        assertThatThrownBy(() -> new TransferReadRepository(db).lockedRequest(1)).hasMessage("TRANSFER_NOT_FOUND");
        assertThatThrownBy(() -> new TransferProxyReceiptPort(db, transfers).lockHeader(1)).hasMessage("TRANSFER_NOT_FOUND");
        var empty = mock(TransferViews.Detail.class);
        when(empty.items()).thenReturn(List.of());
        when(transfers.get(actor, 1)).thenReturn(empty);
        assertThatThrownBy(() -> new InventoryTransferPort(transfers).progress(actor, 1))
                .isInstanceOf(IllegalStateException.class).hasMessage("Inventory transfer must have exactly one asset");
    }

    @Test
    void translatedFailuresPreserveStatusAndRequestId() {
        var request = new MockHttpServletRequest();
        var errors = new TransferErrorHandler();
        var proxy = new TransferProxyErrorHandler();
        var failure = new TransferFailure("TRANSFER_LOCK_CHANGED", 409);
        assertThat(errors.conflict(request).getBody().getRequestId()).isNotNull();
        assertThat(proxy.failure(failure, request).getBody().getRequestId()).isNotNull();
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        assertThat(proxy.failure(failure, request).getBody().getRequestId()).isEqualTo(id);
        var response = errors.asset(new AssetHandoverPort.Failure("ASSET_UNAVAILABLE", 503), request);
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getBody().getRequestId()).isEqualTo(id);
    }
}
