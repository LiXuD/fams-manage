package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class WarehouseActionGuardTest {
    @ParameterizedTest
    @CsvSource({"cancel,COMPLETED,true,A,inspection", "recovery,WAITING_DELIVERY,true,A,inspection",
            "recover,WAITING_DELIVERY,true,A,inspection", "recover,RECOVERY_PENDING_CANCEL,false,A,inspection",
            "recover,RECOVERY_PENDING_CANCEL,true,A,", "recover,RECOVERY_PENDING_CANCEL,true,A,' '",
            "recover,RECOVERY_PENDING_CANCEL,true,,inspection"})
    void invalidStateOrMissingPhysicalEvidenceBlocksRecovery(String action, String state, boolean returned,
            String code, String proof) {
        var service = new RequisitionHandoverService(null, null, new ObjectMapper(), Clock.systemUTC(),
                null, null, null, null, null);
        var item = new RequisitionHandoverRepository.Allocation(1, 2, 3, 4, 5, 6, state, 7, "{}", null);
        var input = new HandoverInput.WarehouseAction(1, 2, 3, "核验", code, proof, returned);
        String expected = state.equals("RECOVERY_PENDING_CANCEL")
                ? "HANDOVER_RECOVERY_EVIDENCE_REQUIRED" : "HANDOVER_CANCEL_STATE_INVALID";
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "verifyWarehouseAction", item, action, input))
                .isInstanceOf(RequisitionFailure.class).hasMessage(expected);
    }
}
