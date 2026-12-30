package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThat;

import com.fams.asset.AssetHandoverPort;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

class LoanErrorContractTest {
    @ParameterizedTest
    @ValueSource(ints = {409, 503})
    void assetErrorsRetainStatusAndTypedCorrelation(int status) {
        var handler = new LoanErrorHandler();
        var request = new MockHttpServletRequest();
        var failure = new AssetHandoverPort.Failure("ASSET_UNAVAILABLE", status);
        var response = handler.assetFailure(failure, request);
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        assertThat(response.getBody().getCode()).isEqualTo("ASSET_UNAVAILABLE");
        assertThat(response.getBody().getRequestId()).isNotNull();
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        assertThat(handler.assetFailure(failure, request).getBody().getRequestId()).isEqualTo(id);
    }
}
