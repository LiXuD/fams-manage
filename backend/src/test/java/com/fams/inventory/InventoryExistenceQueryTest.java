package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class InventoryExistenceQueryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);

    @ParameterizedTest
    @CsvSource({"0,false", "1,true", ",false"})
    void aggregateCountsOnlyRecognizePositiveResults(Long count, boolean expected) {
        when(db.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(count);
        var selection = new InventorySelectionRepository(db);
        assertThat(selection.hasLinks(1)).isEqualTo(expected);
        assertThat(selection.hasLinks(1, "LOCATION")).isEqualTo(expected);
        assertThat(selection.roundHasDecisions(1, 2, 3)).isEqualTo(expected);
        assertThat(new InventoryObservationRepository(db).containsResponsibleEmployee(1, "2")).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lockedLookupsDistinguishMissingAndPresentRows(boolean present) {
        when(db.queryForList(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(present ? List.of(1L) : List.of());
        var readiness = new InventoryReadinessRepository(db);
        var seal = new InventorySealSourceRepository(db);
        assertThat(readiness.hasRoundResult(1, 2)).isEqualTo(present);
        assertThat(readiness.hasAcceptedSelection(1, 2)).isEqualTo(present);
        assertThat(seal.hasUnobservedReason(1, 2, 3)).isEqualTo(present);
        assertThat(seal.hasItemlessRecollection(1)).isEqualTo(present);
        assertThat(seal.hasNormalAcceptance(1)).isEqualTo(present);
        assertThat(new InventoryObservationRepository(db).hasObservation(1, "event")).isEqualTo(present);
        assertThat(new InventorySelectionRepository(db).hasCounterDisposition(1, 2L, 3)).isEqualTo(present);
        assertThat(new InventoryFindingRepository(db).hasLockedLinkForAnotherObservation(1, 2)).isEqualTo(present);
        assertThat(new InventoryLateRegistrationRepository(db, null).alreadyRegistered(1)).isEqualTo(present);
    }

    @Test
    void emptySelectionDoesNotQueryAndMissingLateItemIsNeverZero() {
        assertThat(new InventoryReadinessRepository(db).missingReasons(1, List.of())).isEmpty();
        var late = mock(InventoryLateRepository.class);
        when(late.sharedAssetId(1, 2)).thenReturn(null);
        var registration = new InventoryLateRegistrationRepository(db, late);
        assertThatThrownBy(() -> registration.assetId(1, 2))
                .isInstanceOf(org.springframework.dao.EmptyResultDataAccessException.class);
        verifyNoInteractions(db);
    }

    @Test
    void emptyTaskResultAndRevocationAreExplicit() {
        var tasks = new InventoryTaskRepository(db);
        assertThatThrownBy(() -> tasks.task(2, true)).hasMessage("INVENTORY_TASK_NOT_FOUND");
        when(db.queryForList(contains("SELECT revoked_at"), eq(LocalDateTime.class), eq(2L), eq(3L)))
                .thenReturn(java.util.Collections.singletonList(null)).thenReturn(List.of(LocalDateTime.MIN));
        assertThat(tasks.participantRevoked(2, 3)).isFalse();
        assertThat(tasks.participantRevoked(2, 3)).isTrue();
        when(db.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        assertThat(tasks.visibleTasks(false, 3, 1, 10).total()).isZero();
        assertThat(tasks.visibleTasks(true, 3, 1, 10).total()).isZero();
        verify(db).queryForObject(anyString(), eq(Long.class), eq(3L));
        assertThat(new InventorySealSourceRepository(db).subjects(List.of())).isEmpty();
    }

    @Test
    void optionalSnapshotFieldsDoNotSynthesizeEmptyObjects() {
        var json = new ObjectMapper();
        var task = mock(InventoryTaskRepository.Task.class);
        var item = mock(InventoryTaskRepository.Item.class);
        var event = mock(InventorySelectionRepository.Event.class);
        assertThat(InventoryViews.inventoryTaskRow(json, task).rangeJson()).isNull();
        assertThat(InventoryViews.inventoryLateTaskHeader(json, task).rangeJson()).isNull();
        assertThat(InventoryViews.inventoryItemRow(json, item).snapshotJson()).isNull();
        assertThat(SelectionViews.selectionEvent(json, event).physicalSnapshotJson()).isNull();
        var snapshots = new InventorySealSnapshots(null, json);
        String value = ReflectionTestUtils.invokeMethod(snapshots, "snapshotTime", (Object) null);
        assertThat(value).isNull();
        assertThat(InventoryLatePolicy.requiresRecheck("FINDING", json.createObjectNode())).isTrue();
    }

    @Test
    void legacyJsonColumnsHandleNullNativeAndSerializedForms() {
        var json = new ObjectMapper();
        for (Class<?> type : List.of(SelectionViews.class, SealViews.class, InventoryViews.class)) {
            String method = type == InventoryViews.class ? "inventoryLateNode" : "node";
            JsonNode missing = ReflectionTestUtils.invokeMethod(type, method, json, Map.of(), "data");
            assertThat(missing).isNull();
            JsonNode present = ReflectionTestUtils.invokeMethod(type, method, json, Map.of("data", "{\"n\":1}"), "data");
            assertThat(present.path("n").asInt()).isOne();
        }
        JsonNode nativeValue = ReflectionTestUtils.invokeMethod(InventoryViews.class, "inventoryLateNode",
                json, Map.of("data", Map.of("count", 1)), "data");
        assertThat(nativeValue.path("count").asInt()).isOne();
        JsonNode composite = ReflectionTestUtils.invokeMethod(InventoryViews.class, "inventoryWireField",
                json, "asset_id", json.readTree("[1,2]"));
        assertThat(composite.asText()).isEqualTo("[1,2]");
        var response = new InventoryErrorHandler().failure(new InventoryFailure(503, "UNAVAILABLE"),
                new MockHttpServletRequest());
        assertThat(response.getStatusCode().value()).isEqualTo(503);
    }
}
