package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.proxy.ProxyReceiptPort;
import com.fams.proxy.ProxyViews;
import com.fams.targetchange.TargetChangeFailure;
import java.math.BigInteger;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class RepairReturnContractTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RepairTargetChangePort targets = new RepairTargetChangePort(null, json, null);
    private final RepairService service = new RepairService(null, null, null, json, Clock.systemUTC(),
            null, null, null, null, null, null, null, null);

    @Test
    void normalizeOnlyPositiveIdsAndIntegralNonnegativeVersions() {
        invalid(null);
        invalid(json.createArrayNode());
        invalid(json.createObjectNode().put("custodyType", "STORAGE"));
        var input = json.createObjectNode().put("custodyType", "SHARED").put("organizationId", "01")
                .put("employeeId", "2").put("locationId", "3").put("organizationVersion", 0)
                .put("employeeVersion", 1).put("locationVersion", 2);
        assertThat(targets.canonicalTarget(input).path("organizationId").asText()).isEqualTo("1");
        for (var field : List.of("employeeId", "organizationId", "locationId")) {
            invalid(input.deepCopy().put(field, "0"));
            invalid(input.deepCopy().put(field, "invalid"));
        }
        for (var field : List.of("employeeVersion", "organizationVersion", "locationVersion")) {
            invalid(input.deepCopy().put(field, -1));
            invalid(input.deepCopy().put(field, 1.5));
            invalid(input.deepCopy().put(field, BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE)));
        }
    }

    private void invalid(JsonNode node) {
        assertThatThrownBy(() -> targets.canonicalTarget(node))
                .isInstanceOf(TargetChangeFailure.class).hasMessage("REPAIR_RETURN_TARGET_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"0,user,2,false,[1]", "1,,2,false,[1]", "1,' ',2,false,[1]",
            "1,user,3,false,[1]", "1,user,2,false,{}", "1,user,2,false,[]"})
    void proxyRequiresSignedReceiptAndEvidence(long confirmation, String signer, long employee,
            boolean delegated, String evidence) {
        assertThatThrownBy(() -> proxy(confirmation, signer, employee, delegated, evidence))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_PROXY_EVIDENCE_REQUIRED");
    }

    @Test
    void explicitDelegationMayUseDifferentSigner() {
        assertThatCode(() -> proxy(1, "signer", 3, true, "[1]")).doesNotThrowAnyException();
        assertThatCode(() -> proxy(1, "signer", 2, false, "[1]")).doesNotThrowAnyException();
    }

    private void proxy(long confirmation, String signer, long employee, boolean delegated, String evidence) {
        var proof = mock(ProxyReceiptPort.ExecutionEvidence.class);
        when(proof.actualSigner()).thenReturn(signer);
        when(proof.actualSignerEmployeeId()).thenReturn(employee);
        when(proof.delegatedReceipt()).thenReturn(delegated);
        when(proof.evidenceJson()).thenReturn(evidence);
        var actual = mock(ProxyViews.RepairSnapshot.class);
        when(actual.targetEmployeeId()).thenReturn("2");
        ReflectionTestUtils.invokeMethod(service, "validateProxyReceipt", confirmation, proof, actual);
    }

    @ParameterizedTest
    @CsvSource({"CLOSED,1,2,3,4", "WAREHOUSE_PROCESSING,9,2,3,4", "WAREHOUSE_PROCESSING,1,9,3,4",
            "WAREHOUSE_PROCESSING,1,2,9,4", "WAREHOUSE_PROCESSING,1,2,3,9"})
    void scrapHandoffRejectsStaleIdentityAndVersions(String status, long version, long asset,
            long assetVersion, long owner) {
        var header = mock(RepairReadRows.Header.class);
        when(header.repairStatus()).thenReturn(status);
        when(header.version()).thenReturn(version);
        when(header.assetId()).thenReturn(asset);
        when(header.assetVersion()).thenReturn(assetVersion);
        when(header.processorAccountId()).thenReturn(owner);
        Boolean matches = ReflectionTestUtils.invokeMethod(service, "matchesScrapHandoff", header, 1L, 2L, 3L, 4L);
        assertThat(matches).isFalse();
    }
}
