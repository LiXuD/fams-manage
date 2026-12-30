package com.fams.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetTransferPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.targetchange.TargetChangeFailure;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class TransferTargetGuardTest {
    private final ObjectMapper json = new ObjectMapper();
    private final TransferService transfers = new TransferService(null, null, json, Clock.systemUTC(),
            null, null, null);
    private final TransferTargetChangePort targets = new TransferTargetChangePort(transfers, null, json);

    @Test
    void changedTargetRequiresLocationCustodyAndCurrentVersions() {
        invalid(json.nullNode());
        var input = json.createObjectNode().put("locationId", 0);
        invalid(input);
        invalid(input.put("locationId", 1));
        invalid(input.put("custodyType", "PERSONAL"));
        input.putObject("referenceVersions").put("location", -1);
        invalid(input);
    }

    private void invalid(JsonNode input) {
        assertThatThrownBy(() -> targets.canonicalTarget(input))
                .isInstanceOf(TargetChangeFailure.class).hasMessage("TRANSFER_TARGET_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"1,2,PERSONAL,3,,false", "9,2,PERSONAL,3,,true", "1,9,PERSONAL,3,,true",
            "1,2,SHARED,,3,true", "1,2,PERSONAL,9,,true", "1,2,PERSONAL,3,9,true"})
    void onlyPhysicalMovementWithoutCustodyChangeSkipsReceipt(
            long owner, long user, String type, Long employee, Long shared, boolean expected) {
        var source = mock(AssetTransferPort.Snapshot.class);
        when(source.owningOrganizationId()).thenReturn(1L);
        when(source.usingOrganizationId()).thenReturn(2L);
        when(source.custodyType()).thenReturn("PERSONAL");
        when(source.responsibleEmployeeId()).thenReturn(3L);
        when(source.departmentResponsibleEmployeeId()).thenReturn(null);
        var target = new AssetTransferPort.Custody(owner, type, user, employee, shared, null, 7);
        Boolean required = ReflectionTestUtils.invokeMethod(transfers, "receiptRequired", source, target);
        assertThat(required).isEqualTo(expected);
    }

    @Test
    void managersMustOwnTheUsingOrganizationUnlessPersonallyResponsible() {
        var current = mock(RequisitionActorContext.Current.class);
        var source = mock(AssetTransferPort.Snapshot.class);
        when(current.employeeId()).thenReturn(1L);
        when(current.organizationId()).thenReturn(2L);
        when(current.has(Role.DEPARTMENT_ASSET_MANAGER)).thenReturn(true);
        when(source.usingOrganizationId()).thenReturn(null);
        when(source.responsibleEmployeeId()).thenReturn(null);
        when(source.departmentResponsibleEmployeeId()).thenReturn(null);
        Runnable check = () -> ReflectionTestUtils.invokeMethod(transfers, "sourceAllowed", current, source);
        assertThatThrownBy(check::run).hasMessage("TRANSFER_SOURCE_FORBIDDEN");
        when(source.usingOrganizationId()).thenReturn(9L);
        assertThatThrownBy(check::run).hasMessage("TRANSFER_SOURCE_FORBIDDEN");
        when(source.usingOrganizationId()).thenReturn(2L);
        assertThatCode(check::run).doesNotThrowAnyException();
        when(current.has(Role.DEPARTMENT_ASSET_MANAGER)).thenReturn(false);
        when(source.departmentResponsibleEmployeeId()).thenReturn(1L);
        assertThatCode(check::run).doesNotThrowAnyException();
    }
}
