package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.OrganizationCreateRequest;
import com.fams.product.contract.model.OrganizationReference;
import com.fams.product.contract.model.OrganizationUpdateRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class IdentityWriteBoundaryTest {
    private final IdentityMasterDataRepository repository = mock(IdentityMasterDataRepository.class);
    private final IdentityImportParser parser = mock(IdentityImportParser.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final IdentityMasterDataService service = new IdentityMasterDataService(repository,
            mock(MasterDataPhoneCodec.class), mock(MasterDataFingerprint.class), parser,
            new ObjectMapper(), Clock.systemUTC(), events);
    private final UUID request = UUID.randomUUID();

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void blankIdentityValuesFailBeforeInsert(String value) {
        invalid(() -> service.createOrganization(1, new OrganizationCreateRequest(value, "name"), "k", request));
        invalid(() -> service.createOrganization(1, new OrganizationCreateRequest("A", value), "k", request));
        when(repository.findOrganizationByCode("A")).thenReturn(organization(1, "ACTIVE"));
        invalid(() -> submit(new IdentityImportRow(2, RecordType.ORGANIZATION, ImportAction.UPDATE,
                "A", value, null, null, null, 1L)));
        verify(repository, never()).insertOrganization(any());
    }

    @Test
    void selfParentAndDescendantRejectedOnBothWritePaths() {
        var current = organization(1, "ACTIVE");
        var child = organization(2, "ACTIVE");
        when(repository.findOrganization(1)).thenReturn(current);
        when(repository.findOrganization(2)).thenReturn(child);
        when(repository.findOrganizationByCode("A")).thenReturn(current);
        when(repository.findOrganizationByCode("B")).thenReturn(child);
        when(repository.countOrganizationCycle(1, 2)).thenReturn(1);
        for (var parent : List.of(current, child)) {
            var change = new OrganizationUpdateRequest();
            change.setParentOrganization(new OrganizationReference(Long.toString(parent.id()), 1L));
            dependency(() -> service.updateOrganization(7, 1, 1, change, "k", request));
            dependency(() -> submit(new IdentityImportRow(2, RecordType.ORGANIZATION, ImportAction.UPDATE,
                    "A", "name", parent.code(), null, null, 1L)));
        }
    }

    @Test
    void disabledParentRejectedByReferenceAndCode() {
        var disabled = organization(2, "DISABLED");
        when(repository.findOrganization(2)).thenReturn(disabled);
        when(repository.findOrganizationByCode("B")).thenReturn(disabled);
        var create = new OrganizationCreateRequest("A", "name");
        create.setParentOrganization(new OrganizationReference("2", 1L));
        dependency(() -> service.createOrganization(7, create, "k", request));
        dependency(() -> submit(new IdentityImportRow(2, RecordType.ORGANIZATION, ImportAction.CREATE,
                "A", "name", "B", null, null, null)));
    }

    @Test
    void importedEmployeesNeedOrganizationAndChangesNeedVersion() {
        invalid(() -> submit(new IdentityImportRow(2, RecordType.EMPLOYEE, ImportAction.CREATE,
                "E", "name", null, null, null, null)));
        invalid(() -> submit(new IdentityImportRow(3, RecordType.ORGANIZATION, ImportAction.DISABLE,
                "A", null, null, null, null, null)));
    }

    @Test
    void failedPersistenceDoesNotPublishSuccess() {
        when(repository.findOrganization(1)).thenReturn(organization(1, "ACTIVE"));
        var change = new OrganizationUpdateRequest();
        change.setName("  ");
        var failure = assertThrows(MasterDataOperationException.class,
                () -> service.updateOrganization(7, 1, 1, change, "k", request));
        assertThat(failure.code()).isEqualTo("MASTER_DATA_VERSION_CONFLICT");
        var create = new OrganizationCreateRequest("B", "name");
        assertThrows(IllegalStateException.class, () -> service.createOrganization(7, create, "k", request));
        org.mockito.Mockito.verifyNoInteractions(events);
    }

    @Test
    void authorizationScopeStillBlocksDisableByImport() {
        when(repository.findOrganizationByCode("A")).thenReturn(organization(1, "ACTIVE"));
        when(repository.findOrganization(1)).thenReturn(organization(1, "ACTIVE"));
        when(repository.countActiveAuthorizationScopes(1)).thenReturn(1);
        dependency(() -> submit(new IdentityImportRow(2, RecordType.ORGANIZATION, ImportAction.DISABLE,
                "A", null, null, null, null, 1L)));
    }

    private OrganizationRow organization(long id, String status) {
        return new OrganizationRow(id, id == 1 ? "A" : "B", "name", null, null, status, 1,
                Instant.EPOCH, Instant.EPOCH);
    }

    private void submit(IdentityImportRow row) {
        when(parser.parse("csv")).thenReturn(List.of(row));
        service.importIdentity(7, "csv", "k", request);
    }

    private void invalid(Executable action) {
        assertThat(assertThrows(MasterDataOperationException.class, action).code()).isEqualTo("MASTER_DATA_INVALID");
    }

    private void dependency(Executable action) {
        assertThat(assertThrows(MasterDataOperationException.class, action).code())
                .isEqualTo("MASTER_DATA_DEPENDENCY_CONFLICT");
    }

    @Test
    void unrelatedParentAndOrganizationWithoutDependenciesReachVersionCheck() {
        when(repository.findOrganization(1)).thenReturn(organization(1, "ACTIVE"));
        when(repository.findOrganization(2)).thenReturn(organization(2, "ACTIVE"));
        var change = new OrganizationUpdateRequest().parentOrganization(new OrganizationReference("2", 1L));
        assertThat(assertThrows(MasterDataOperationException.class,
                () -> service.updateOrganization(7, 1, 1, change, "key", request)).code())
                .isEqualTo("MASTER_DATA_VERSION_CONFLICT");
        assertThat(assertThrows(MasterDataOperationException.class,
                () -> service.disableOrganization(7, 1, 1, "关闭", "other", request)).code())
                .isEqualTo("MASTER_DATA_VERSION_CONFLICT");
        var child = new OrganizationRow(3, "C", "子部门", 1L, 1L, "ACTIVE", 1, Instant.EPOCH, Instant.EPOCH);
        when(repository.findOrganization(3)).thenReturn(child);
        assertThat(service.getOrganization(3).getParentOrganization().getId()).isEqualTo("1");
    }

    @Test
    void rootImportAndBlankPhoneAreNotPhoneCorrections() {
        var root = new IdentityImportRow(2, RecordType.ORGANIZATION, ImportAction.CREATE,
                "A", "部门", null, null, null, null);
        assertThrows(IllegalStateException.class, () -> submit(root));
        var employee = mock(EmployeeRow.class);
        when(employee.id()).thenReturn(1L);
        for (String phone : List.of("  ", "fixture")) {
            var failure = assertThrows(MasterDataOperationException.class, () -> ReflectionTestUtils.invokeMethod(
                    service, "updateEmployeeInternal", 7L, employee, "E1", "员工", 2L, phone, request));
            assertThat(failure.code()).isEqualTo(phone.isBlank()
                    ? "MASTER_DATA_VERSION_CONFLICT" : "EMPLOYEE_PHONE_CORRECTION_REQUIRED");
        }
    }

    @Test
    void rootProjectionHasNoParentAndDisableChecksCurrentState() {
        when(repository.findOrganization(1)).thenReturn(organization(1, "DISABLED"));
        assertThat(service.getOrganization(1).getParentOrganization()).isNull();
        dependency(() -> service.disableOrganization(7, 1, 1, "关闭", "k", request));
    }

    @Test
    void disablingIndependentOrganizationRecordsNewVersionAndAudit() {
        var disabled = new OrganizationRow(1, "A", "name", null, null, "DISABLED", 2, Instant.EPOCH, Instant.EPOCH);
        when(repository.findOrganization(1)).thenReturn(organization(1, "ACTIVE"), disabled);
        when(repository.disableOrganization(eq(1L), eq(1L), eq(7L), any())).thenReturn(1);
        when(repository.insertAudit(eq(7L), eq(request.toString()), any(), contains("ORGANIZATION_DISABLED")))
                .thenReturn(1);
        when(repository.insertIdempotency(eq(7L), eq("disableOrganization"), eq("key"), any(), eq(200),
                anyString(), eq("ORGANIZATION"), eq(1L), eq(2L), any(), any())).thenReturn(1);
        var result = service.disableOrganization(7, 1, 1, "部门已撤销", "key", request);
        assertThat(result.getStatus().name()).isEqualTo("DISABLED");
        assertThat(result.getVersion()).isEqualTo(2);
        verify(repository).insertAudit(eq(7L), eq(request.toString()), any(), contains("ORGANIZATION_DISABLED"));
    }
}
