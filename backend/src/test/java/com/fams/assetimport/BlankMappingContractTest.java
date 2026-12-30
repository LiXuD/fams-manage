package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

class BlankMappingContractTest {
    @Test
    void explicitMappingIsPreservedAndOnlySelectedBatchIsQueried() {
        var actor = mock(AssetActorContext.class);
        when(actor.requireWarehouseOperator()).thenReturn(new AssetActorContext.Actor(1, "worker", true, false, "W", "req"));
        var batches = mock(AssetImportBatchService.class);
        var controller = new AssetImportController(batches, actor);
        var batch = UUID.randomUUID();
        var mapping = Map.of("serialNumber", "设备序号");
        controller.preview(batch, 7, new AssetImportController.MappingRequest(mapping));
        verify(batches).preview(1, batch, 7, mapping);

        var issues = mock(InitialImportIssueRepository.class);
        var service = new InitialImportIssueService(issues, null, new ObjectMapper(), Clock.systemUTC());
        var capture = ArgumentCaptor.forClass(InitialImportIssueRepository.Search.class);
        service.list(new InitialImportIssueService.Filters(null, null, null, null, null, null, null, false, 1), null);
        verify(issues).find(capture.capture());
        assertThat(capture.getValue().batchId()).isNull();
    }

    @Test
    void locationIsOptionalForFactoryButRequiredForTransferredInternalRepair() {
        assertThat(locationProblems("返厂维修", "已寄出", "")).isEmpty();
        assertThat(locationProblems("返厂维修", "已寄出", "unknown")).containsExactly("REFERENCE_NOT_FOUND");
        assertThat(locationProblems("维修中", "移出接修", "")).containsExactly("REQUIRED");
        assertThat(locationProblems("维修中", "原地维修", "unknown")).isEmpty();
    }

    private List<String> locationProblems(String state, String stage, String location) {
        var fields = Map.of("资产状态", state, "当前维修阶段", stage, "维修前状态", "在库", "接修位置编码", location);
        var parsed = new AssetImportWorkbook.Parsed(List.copyOf(fields.keySet()),
                List.of(new AssetImportWorkbook.DataRow(2, fields)), List.of());
        var catalog = new AssetImportPreflight.Catalog(List.of(), List.of(), List.of(), List.of(),
                List.of(), Set.of(), Set.of());
        return AssetImportPreflight.check(parsed, Map.of(), catalog, Instant.EPOCH).errors().stream()
                .filter(error -> "接修位置编码".equals(error.column())).map(AssetImportWorkbook.CellError::reason).toList();
    }
}
