package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;

import com.fams.asset.AssetHandoverPort;
import com.fams.inbound.FactoryReplacementInboundPort;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

class RepairErrorContractTest {
    @ParameterizedTest
    @ValueSource(ints = {409, 503})
    void linkedServicesPreserveStatusCodeAndCorrelation(int status) {
        var handler = new RepairErrorHandler();
        var request = new MockHttpServletRequest();
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        var responses = List.of(
                handler.replacementInbound(new FactoryReplacementInboundPort.Failure("INBOUND_ERROR", status), request),
                handler.asset(new AssetHandoverPort.Failure("ASSET_ERROR", status), request),
                handler.failure(new RepairFailure(status, "REPAIR_ERROR"), request));
        assertThat(responses).extracting(response -> response.getBody().getCode())
                .containsExactly("INBOUND_ERROR", "ASSET_ERROR", "REPAIR_ERROR");
        assertThat(responses).allSatisfy(response -> {
            assertThat(response.getStatusCode().value()).isEqualTo(status);
            assertThat(response.getBody().getRequestId()).isEqualTo(id);
            assertThat(response.getBody().getFieldErrors()).isEmpty();
        });
    }
}
