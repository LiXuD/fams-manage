package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class RepairRecipientIntegrityTest {
    private static final String SOURCE = """
            {"custodyType":"PERSONAL","usingOrganizationId":3,"responsibleEmployeeId":4,
             "locationId":5,"lifecycle":"IN_USE"}
            """;
    private static final String TARGET = """
            {"custodyType":"PERSONAL","employeeId":4,"organizationId":3,"locationId":5,
             "employeeVersion":1,"organizationVersion":2,"locationVersion":3,"receiverAccountId":6}
            """;
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetHandoverPort identity = mock(AssetHandoverPort.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AssetRepairPort service = new AssetRepairPort(db, json, null, identity);

    @BeforeEach
    void source() {
        card(3L, 4L, 5L);
    }

    private void card(Long org, Long person, Long location) {
        var row = new AssetRepairPort.AssetState(1, "A", "设备", 1, "UNDER_REPAIR", "PERSONAL",
                org, 3L, person, null, null, location, "办公室", "ACTIVE", "NORMAL", null);
        doReturn(List.of(row)).when(db).query(contains("FROM fams_asset a"), ArgumentMatchers.<RowMapper<?>>any(),
                eq(1L));
    }

    @ParameterizedTest
    @CsvSource({",4,5", "3,,5", "3,4,"})
    void cannotResolveIncompleteOriginalTarget(Long org, Long person, Long location) {
        card(org, person, location);
        var source = json.createObjectNode().put("custodyType", "PERSONAL")
                .put("usingOrganizationId", org).put("responsibleEmployeeId", person).put("locationId", location);
        assertThatThrownBy(() -> service.returnTarget(1, 1, source.toString()))
                .hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
    }

    @ParameterizedTest
    @CsvSource({"DISABLED,ACTIVE,3,1,2", "ACTIVE,DISABLED,3,1,2", "ACTIVE,ACTIVE,7,1,2",
            "ACTIVE,ACTIVE,3,9,2", "ACTIVE,ACTIVE,3,1,9"})
    void recipientMustRemainActiveInApprovedOrganization(
            String employee, String organization, long org, long employeeVersion, long orgVersion) {
        recipient(employee, organization, org, employeeVersion, orgVersion);
        assertThatThrownBy(() -> service.returnTarget(1, 1, SOURCE)).hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
        assertThatThrownBy(() -> service.proxyReturnTarget(1, 1, SOURCE, TARGET))
                .hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
    }

    @Test
    void missingRecipientAccountOrLocationVersionBlocksDelivery() {
        assertThatThrownBy(() -> service.returnTarget(1, 1, SOURCE)).hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
        assertThatThrownBy(() -> service.proxyReturnTarget(1, 1, SOURCE, TARGET))
                .hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
        recipient("ACTIVE", "ACTIVE", 3, 1, 2);
        assertThatThrownBy(() -> service.returnTarget(1, 1, SOURCE)).hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
        account();
        assertThatThrownBy(() -> service.returnTarget(1, 1, SOURCE)).hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
    }

    @ParameterizedTest
    @CsvSource({"2,2,3,IN_USE", "1,3,3,IN_USE", "1,2,4,IN_USE", "1,2,3,IN_STOCK"})
    void closedReturnRequiresThreeVersionsAndReturnableLifecycle(long employee, long org, long place,
            String lifecycle) throws Exception {
        recipient("ACTIVE", "ACTIVE", 3, 1, 2);
        account();
        when(db.queryForList(contains("SELECT version FROM fams_location"), eq(Long.class), eq(5L)))
                .thenReturn(List.of(3L));
        location("OFFICE", null, "ACTIVE", 3);
        String source = SOURCE.replace("IN_USE", lifecycle);
        assertThatThrownBy(() -> service.closeReturned(1, 1, source, "A", employee, org, place, 7, 8, Instant.EPOCH))
                .hasMessage("REPAIR_RETURN_TARGET_CHANGED");
        verifyNoInteractions(identity);
    }

    @ParameterizedTest
    @CsvSource({"DISABLED,1", "ACTIVE,2"})
    void inactiveOrStaleWarehouseCannotReceiveAsset(String status, long version) {
        warehouse(status, version);
        rejectStorage();
    }

    @ParameterizedTest
    @CsvSource({"OFFICE,2,ACTIVE,3", "BIN,9,ACTIVE,3", "BIN,2,DISABLED,3", "BIN,2,ACTIVE,4"})
    void matchingWarehouseStillRequiresAnActiveVersionedBin(String type, long warehouse,
            String status, long version) throws Exception {
        warehouse("ACTIVE", 1);
        location(type, warehouse, status, version);
        when(db.queryForList(contains("SELECT status FROM fams_warehouse"), eq(String.class), eq(warehouse)))
                .thenReturn(List.of("ACTIVE"));
        rejectStorage();
    }

    @Test
    void warehouseAndBinCannotDisappearBetweenLookups() throws Exception {
        rejectStorage();
        warehouse("ACTIVE", 1);
        rejectStorage();
        location("BIN", 2L, "ACTIVE", 3);
        rejectStorage();
        when(db.queryForList(contains("SELECT status FROM fams_warehouse"), eq(String.class), eq(2L)))
                .thenReturn(List.of("DISABLED"));
        rejectStorage();
    }

    private void rejectStorage() {
        assertThatThrownBy(() -> service.closeToStorage(1, 1, "A", 2, 1, 5, 3, 7, 8, Instant.EPOCH))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("REPAIR_INBOUND_TARGET_CHANGED");
        verifyNoInteractions(identity);
    }

    private void account() {
        when(db.queryForList(contains("fams_system_account"), eq(Long.class), any(Object[].class)))
                .thenReturn(List.of(6L));
    }

    private void warehouse(String status, long version) {
        var warehouse = json.createObjectNode().put("status", status).put("version", version);
        doAnswer(call -> {
            DataClassRowMapper<?> mapper = call.getArgument(1);
            return List.of(json.treeToValue(warehouse, mapper.getMappedClass()));
        }).when(db).query(contains("FROM fams_warehouse"), ArgumentMatchers.<RowMapper<?>>any(), eq(2L));
    }

    private void recipient(String employee, String organization, long org, long employeeVersion, long orgVersion) {
        var person = json.createObjectNode().put("name", "接收人").put("status", employee)
                .put("organizationName", "部门").put("organizationStatus", organization)
                .put("organizationId", org).put("version", employeeVersion).put("organizationVersion", orgVersion);
        doAnswer(call -> {
            DataClassRowMapper<?> mapper = call.getArgument(1);
            return List.of(json.treeToValue(person, mapper.getMappedClass()));
        }).when(db).query(contains("FROM fams_employee"), ArgumentMatchers.<RowMapper<?>>any(), eq(4L));
    }

    private void location(String type, Long warehouse, String status, long version) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString("location_type")).thenReturn(type);
        when(row.getString("status")).thenReturn(status);
        when(row.getObject("warehouse_id", Long.class)).thenReturn(warehouse);
        when(row.getLong("version")).thenReturn(version);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("FROM fams_location"), ArgumentMatchers.<RowMapper<?>>any(), eq(5L));
    }

    @ParameterizedTest
    @CsvSource({"STORAGE", "SHARED"})
    void originalTargetRejectsUnsupportedOrChangedCustody(String custody) {
        String source = json.createObjectNode().put("custodyType", custody).toString();
        assertThatThrownBy(() -> service.returnTarget(1, 1, source))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("REPAIR_RETURN_TARGET_CHANGED");
        verifyNoInteractions(identity);
    }

    @ParameterizedTest
    @CsvSource({"SHARED,4,3", "PERSONAL,7,3", "PERSONAL,4,8"})
    void borrowedReturnCannotChangeCustodyBorrowerOrOrganization(String custody, long person, long org) {
        var source = json.readValue(SOURCE, tools.jackson.databind.node.ObjectNode.class).put("lifecycle", "BORROWED");
        var target = json.readValue(TARGET, tools.jackson.databind.node.ObjectNode.class)
                .put("custodyType", custody).put("employeeId", person).put("organizationId", org);
        assertThatThrownBy(() -> service.approvedReturnTarget(1, 1, source.toString(), target.toString()))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("REPAIR_LOAN_BORROWER_CHANGE_FORBIDDEN");
        verifyNoInteractions(identity);
    }
}
