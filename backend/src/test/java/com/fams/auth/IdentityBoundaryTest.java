package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fams.product.contract.model.CatalogReference;
import com.fams.product.contract.model.DataScopeGrant;
import com.fams.product.contract.model.DataScopeType;
import com.fams.product.contract.model.OrganizationReference;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class IdentityBoundaryTest {
    @Test
    void rejectShortConfigurationAndMalformedIdentityComponents() {
        assertThrows(IllegalArgumentException.class, () -> new AuthPayloadFingerprint(null));
        assertThrows(IllegalArgumentException.class, () -> new AuthPayloadFingerprint("x".repeat(31)));
        for (String invalid : new String[] {null, " ", "x".repeat(129)}) {
            assertThrows(IllegalArgumentException.class, () -> new MiniWechatIdentityPort.Identity(invalid, "user"));
            assertThrows(IllegalArgumentException.class, () -> new MiniWechatIdentityPort.Identity("app", invalid));
        }
    }

    @Test
    void explicitScopeRequiresMatchingReferenceKind() {
        var org = Set.of(new OrganizationReference().id("1").version(0L));
        var warehouse = Set.of(new CatalogReference().id("2").version(0L));
        var organizations = new DataScopeGrant().scopeType(DataScopeType.SPECIFIED_ORGANIZATIONS)
                .organizations(Set.of()).warehouses(Set.of());
        var warehouses = new DataScopeGrant().scopeType(DataScopeType.SPECIFIED_WAREHOUSES)
                .organizations(Set.of()).warehouses(Set.of());
        reject(organizations);
        reject(warehouses);
        reject(organizations.organizations(org).warehouses(warehouse));
        reject(warehouses.organizations(org).warehouses(warehouse));
        var implicit = java.util.Arrays.stream(DataScopeType.values())
                .filter(type -> !type.name().startsWith("SPECIFIED_")).findFirst().orElseThrow();
        reject(new DataScopeGrant().scopeType(implicit).organizations(org).warehouses(Set.of()));
        reject(new DataScopeGrant().scopeType(implicit).organizations(Set.of()).warehouses(warehouse));
    }

    private void reject(DataScopeGrant grant) {
        var error = assertThrows(AuthOperationException.class, () ->
                ReflectionTestUtils.invokeMethod(AccountAdminService.class, "validateScopeReferences", grant));
        assertThat(error.code()).isEqualTo("AUTH_RELATION_CONFLICT");
    }

    @ParameterizedTest
    @CsvSource({"ENABLED,ACTIVE,ACTIVE,false,true,true", "DISABLED,ACTIVE,ACTIVE,false,true,false",
            "ENABLED,DISABLED,ACTIVE,false,true,false", "ENABLED,ACTIVE,DISABLED,false,true,false",
            "ENABLED,ACTIVE,ACTIVE,true,true,false", "ENABLED,ACTIVE,ACTIVE,false,false,false"})
    void synchronizationRevalidatesEveryPartOfIdentity(String account, String employee, String organization,
            boolean initial, boolean eligible, boolean enabled) {
        var db = mock(JdbcTemplate.class);
        var service = new InventorySynchronizationIdentityPort(db);
        assertThat(service.states(List.of())).isEmpty();
        verifyNoInteractions(db);
        var json = new ObjectMapper();
        var row = json.createObjectNode().put("id", 1).put("name", "人员").put("accountStatus", account)
                .put("employeeStatus", employee).put("organizationStatus", organization)
                .put("initialPasswordRequired", initial).put("eligibleRole", eligible)
                .put("bindingId", 2).put("bindingVersion", 3);
        doAnswer(call -> {
            DataClassRowMapper<?> mapper = call.getArgument(1);
            return List.of(json.treeToValue(row, mapper.getMappedClass()));
        }).when(db).query(contains("eligible_role"), org.mockito.ArgumentMatchers
                .<org.springframework.jdbc.core.RowMapper<?>>any(), any(Object[].class));
        assertThat(service.states(List.of(1L))).containsEntry(1L,
                new InventorySynchronizationIdentityPort.State("人员", enabled, 2L, 3L));
    }
}
