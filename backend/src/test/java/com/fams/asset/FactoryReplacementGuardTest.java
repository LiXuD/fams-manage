package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.product.contract.model.AssetCreateRequest;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class FactoryReplacementGuardTest {
    private final AssetService service = mock(AssetService.class);
    private final AssetMapper mapper = mock(AssetMapper.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final AssetFactoryReplacementPort port = new AssetFactoryReplacementPort(
            service, mapper, actors, null, new ObjectMapper(), Clock.systemUTC());

    @BeforeEach
    void warehouse() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
    }

    @Test
    void permissionsPrecedeOriginalCardLookup() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(false);
        reject("new", null, "ASSET_REPLACEMENT_WAREHOUSE_REQUIRED", 400);
        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @CsvSource({"1,ACTIVE,NORMAL,UNDER_REPAIR", "2,DRAFT,NORMAL,UNDER_REPAIR", "2,ACTIVE,LOST,FACTORY_REPAIR",
            "2,ACTIVE,NORMAL,IN_USE"})
    void missingStaleOrUnavailableOriginalCannotBeReplaced(long version, String stage, String status, String lifecycle) {
        reject("new", null, "ASSET_REPLACEMENT_ORIGINAL_CHANGED", 409);
        original(version, stage, status, lifecycle);
        reject("new", null, "ASSET_REPLACEMENT_ORIGINAL_CHANGED", 409);
    }

    @Test
    void replacementRequiresDistinctSerialAndFixedSource() {
        var row = original(2, "ACTIVE", "NORMAL", "FACTORY_REPAIR");
        when(row.serialNumber()).thenReturn(" Old ");
        String code = "ASSET_REPLACEMENT_NEW_SERIAL_REQUIRED";
        reject(null, null, code, 409);
        reject(" ", null, code, 409);
        reject("x".repeat(129), null, code, 409);
        reject(" old ", null, code, 409);
        reject("new", "OTHER", "ASSET_REPLACEMENT_SOURCE_INVALID", 400);
        when(row.serialNumber()).thenReturn(null);
        reject("new", "OTHER", "ASSET_REPLACEMENT_SOURCE_INVALID", 400);
    }

    private AssetLedgerRow original(long version, String stage, String status, String lifecycle) {
        var row = mock(AssetLedgerRow.class);
        when(row.version()).thenReturn(version);
        when(row.cardStage()).thenReturn(stage);
        when(row.exceptionStatus()).thenReturn(status);
        when(row.lifecycleStatus()).thenReturn(lifecycle);
        when(mapper.lock(1)).thenReturn(row);
        return row;
    }

    private void reject(String serial, String source, String code, int status) {
        var input = new AssetCreateRequest().serialNumber(serial).source(source);
        var error = assertThrows(AssetHandoverPort.Failure.class, () ->
                port.create(actor, UUID.randomUUID(), 1, 2, 3, 4, input));
        assertThat(error).hasMessage(code);
        assertThat(error.status()).isEqualTo(status);
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @ValueSource(strings = "FACTORY_REPLACEMENT")
    void replacementSetsCanonicalSourceOnCopyOnly(String source) {
        original(2, "ACTIVE", "NORMAL", "FACTORY_REPAIR");
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        var db = mock(JdbcTemplate.class);
        var replacements = new AssetFactoryReplacementPort(service, mapper, actors, db, new ObjectMapper(), Clock.systemUTC());
        var input = new AssetCreateRequest().serialNumber("new").source(source);
        var created = new com.fams.product.contract.model.Asset().id("9").version(1L);
        when(service.create(any(), any(), anyString())).thenReturn(created);
        var id = UUID.randomUUID();
        assertThat(replacements.create(actor, id, 1, 2, 3, 4, input).id()).isEqualTo("9");
        var copy = org.mockito.ArgumentCaptor.forClass(AssetCreateRequest.class);
        verify(service).create(any(), copy.capture(), eq("factory-replacement:" + id));
        assertThat(copy.getValue()).isNotSameAs(input);
        assertThat(copy.getValue().getSource()).isEqualTo("FACTORY_REPLACEMENT");
        assertThat(input.getSource()).isEqualTo(source);
    }
}
