package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.EmployeeCreateRequest;
import com.fams.product.contract.model.EmployeeUpdateRequest;
import com.fams.product.contract.model.OrganizationReference;
import com.fams.product.contract.model.OrganizationUpdateRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;

class IdentityReplayContractTest {
    private final IdentityMasterDataRepository repository = mock(IdentityMasterDataRepository.class);
    private final MasterDataPhoneCodec phones = mock(MasterDataPhoneCodec.class);
    private final MasterDataFingerprint fingerprints = mock(MasterDataFingerprint.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final IdentityMasterDataService service = new IdentityMasterDataService(repository, phones,
            fingerprints, mock(IdentityImportParser.class), new ObjectMapper(), Clock.systemUTC(), events);
    private final UUID request = UUID.randomUUID();

    @Test
    void organizationReceiptsSurviveLaterStateChanges() {
        receipt("updateOrganization", "a");
        receipt("disableOrganization", "b");
        var update = new OrganizationUpdateRequest();
        update.setName("edited");
        assertThat(service.updateOrganization(7, 3, 2, update, "a", request).getId()).isEqualTo("3");
        assertThat(service.disableOrganization(7, 3, 2, "close", "b", request).getId()).isEqualTo("3");
        verify(repository, never()).findOrganization(anyLong());
        verifyNoInteractions(events);
    }

    @Test
    void employeeReplayDoesNotRepeatStatusChangeOrPhoneProcessing() {
        receipt("createEmployee", "a");
        receipt("updateEmployee", "b");
        receipt("disableEmployee", "c");
        assertThat(service.createEmployee(7, new EmployeeCreateRequest(), "a", request).getId()).isEqualTo("3");
        assertThat(service.updateEmployee(7, 3, 2, new EmployeeUpdateRequest(), "b", request).getId()).isEqualTo("3");
        assertThat(service.changeEmployeeStatus(7, 3, 2, false, "close", "c", request).getId()).isEqualTo("3");
        verify(repository, never()).findEmployee(anyLong());
        verifyNoInteractions(events, phones);
    }

    private void receipt(String operation, String key) {
        when(fingerprints.of(any(String[].class))).thenReturn("digest");
        when(repository.findIdempotency(eq(7L), eq(operation), eq(key), any(Instant.class)))
                .thenReturn(new IdempotencyRow("digest", "{\"id\":\"3\",\"version\":3}"));
    }

    @Test
    void disabledOrganizationPreventsEmployeeActivationAndReassignment() {
        var disabled = new OrganizationRow(4, "A", "org", null, null, "DISABLED", 1, Instant.EPOCH, Instant.EPOCH);
        when(repository.findOrganization(4)).thenReturn(disabled);
        when(repository.findEmployee(3)).thenReturn(employee(3));
        reject(() -> service.changeEmployeeStatus(7, 3, 2, true, "enable", "a", request),
                "MASTER_DATA_DEPENDENCY_CONFLICT");
        var edit = new EmployeeUpdateRequest();
        edit.setOrganization(new OrganizationReference("4", 1L));
        reject(() -> service.updateEmployee(7, 3, 2, edit, "b", request), "MASTER_DATA_DEPENDENCY_CONFLICT");
        verifyNoInteractions(events, phones);
    }

    @Test
    void normalizedNumberCollisionRejectedBeforeHandlingPhone() {
        when(repository.findEmployee(3)).thenReturn(employee(3));
        when(repository.findEmployeeByNumber("E9")).thenReturn(employee(9));
        var edit = new EmployeeUpdateRequest();
        edit.setEmployeeNo(" ｅ９ ");
        reject(() -> service.updateEmployee(7, 3, 2, edit, "k", request), "MASTER_DATA_WRITE_CONFLICT");
        verifyNoInteractions(events, phones);
    }

    private EmployeeRow employee(long id) {
        return new EmployeeRow(id, "E" + id, "name", 4, 1, "DISABLED", 2, Instant.EPOCH, Instant.EPOCH);
    }

    private void reject(Executable operation, String code) {
        assertThat(assertThrows(MasterDataOperationException.class, operation).code()).isEqualTo(code);
    }
}
