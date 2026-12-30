package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.proxy.ProxyViews;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class PreviousConfirmationScopeTest {
    @ParameterizedTest
    @CsvSource({"REQUISITION,2,3", "REPAIR,4,3", "REPAIR,2,4", "REPAIR,2,3"})
    void previousConfirmationMustIdentifySameBusinessAndItem(String type, long business, long item) {
        var repository = mock(ProxyConfirmationRepository.class);
        var previous = mock(ProxyViews.ConfirmationRow.class);
        when(repository.find(1, false)).thenReturn(previous);
        when(previous.businessType()).thenReturn(type);
        when(previous.businessId()).thenReturn(business);
        when(previous.itemId()).thenReturn(item);
        var snapshot = mock(ProxyViews.RepairSnapshot.class);
        when(snapshot.assetCode()).thenReturn("A");
        when(snapshot.targetEmployeeId()).thenReturn("7");
        var input = new RequisitionProxyConfirmationController.Draft(2, 3, Map.of(), "A", "user", 7L,
                Instant.EPOCH, "reason", "phone", false, null, null, "SIGNED_RECEIPT", "CODE_CONFIRMED", null, true, 1L);
        var service = new RequisitionProxyConfirmationService(null, repository, null, List.of(),
                new ObjectMapper(), Clock.systemUTC(), null);
        Runnable validate = () -> ReflectionTestUtils.invokeMethod(
                service, "verifyProxyEvidence", input, snapshot, "REPAIR");
        if ("REPAIR".equals(type) && business == 2 && item == 3) {
            validate.run();
            org.mockito.Mockito.verify(repository).find(1, false);
        } else {
            assertThatThrownBy(validate::run).isInstanceOf(RequisitionFailure.class)
                    .hasMessage("PROXY_RECEIPT_PREVIOUS_MISMATCH");
        }
    }
}
