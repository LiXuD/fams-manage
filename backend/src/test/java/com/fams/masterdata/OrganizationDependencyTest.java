package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class OrganizationDependencyTest {
    private final IdentityMasterDataRepository rows = mock(IdentityMasterDataRepository.class);
    private final IdentityMasterDataService service = new IdentityMasterDataService(rows,
            mock(MasterDataPhoneCodec.class), mock(MasterDataFingerprint.class), new IdentityImportParser(),
            new ObjectMapper(), Clock.fixed(Instant.EPOCH, java.time.ZoneOffset.UTC), null);
    private final UUID request = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(strings = {"DISABLED", "CHILD", "EMPLOYEE", "SCOPE"})
    void disablingRequiresAnActiveOrganizationWithNoRemainingDependencies(String dependency) {
        String state = dependency.equals("DISABLED") ? "DISABLED" : "ACTIVE";
        when(rows.findOrganization(1)).thenReturn(org(1, null, state));
        when(rows.countActiveChildOrganizations(1)).thenReturn(dependency.equals("CHILD") ? 1 : 0);
        when(rows.countActiveEmployees(1)).thenReturn(dependency.equals("EMPLOYEE") ? 1 : 0);
        when(rows.countActiveAuthorizationScopes(1)).thenReturn(dependency.equals("SCOPE") ? 1 : 0);
        reject("MASTER_DATA_DEPENDENCY_CONFLICT", () ->
                service.disableOrganization(2, 1, 0, "停用", "key", request));
        verify(rows, never()).disableOrganization(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void importingAParentCannotCreateDirectOrIndirectCycle() {
        when(rows.findOrganizationByCode("A")).thenReturn(org(1, null, "ACTIVE"));
        when(rows.findOrganizationByCode("B")).thenReturn(org(2, null, "ACTIVE"));
        reject("MASTER_DATA_DEPENDENCY_CONFLICT", () -> update("A"));
        when(rows.countOrganizationCycle(1, 2)).thenReturn(1);
        reject("MASTER_DATA_DEPENDENCY_CONFLICT", () -> update("B"));
        when(rows.findOrganizationByCode("A")).thenReturn(org(1, 2L, "ACTIVE"));
        reject("MASTER_DATA_DEPENDENCY_CONFLICT", () -> update(null));
    }

    @Test
    void importDoesNotBypassIdentityVerificationWhenChangingPhone() {
        when(rows.findEmployeeByNumber("E")).thenReturn(
                new EmployeeRow(1, "E", "员工", 2, 1, "ACTIVE", 0, Instant.EPOCH, Instant.EPOCH));
        when(rows.findOrganizationByCode("B")).thenReturn(org(2, null, "ACTIVE"));
        for (String organization : new String[] {null, "B"}) {
            var row = new IdentityImportRow(2, RecordType.EMPLOYEE, ImportAction.UPDATE,
                    "E", "员工", null, organization, "test-phone", 0L);
            reject("EMPLOYEE_PHONE_CORRECTION_REQUIRED", () -> apply(row));
        }
    }

    private OrganizationRow org(long id, Long parent, String status) {
        return new OrganizationRow(id, id == 1 ? "A" : "B", "组织", parent, 0L, status, 0, Instant.EPOCH, Instant.EPOCH);
    }

    private void update(String parent) {
        apply(new IdentityImportRow(2, RecordType.ORGANIZATION, ImportAction.UPDATE,
                "A", "组织", parent, null, null, 0L));
    }

    private void apply(IdentityImportRow row) {
        ReflectionTestUtils.invokeMethod(service, "importUpdate", 2L, row, request);
    }

    private void reject(String code, Runnable action) {
        assertThat(assertThrows(MasterDataOperationException.class, action::run).code()).isEqualTo(code);
    }
}
