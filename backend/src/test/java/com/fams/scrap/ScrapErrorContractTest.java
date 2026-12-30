package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fams.asset.AssetHandoverPort;
import com.fams.auth.RequisitionActorContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ScrapErrorContractTest {
    @Test
    void rejectedOperationsKeepErrorStatusAndCorrelation() {
        var controller = new ScrapController(mock(ScrapService.class), mock(ScrapReviewService.class),
                mock(ScrapReadService.class), mock(RequisitionActorContext.class));
        var attachments = new ScrapAttachmentErrorHandler();
        var request = new MockHttpServletRequest();
        var failure = new AssetHandoverPort.Failure("SCRAP_ASSET_OR_LOCK_CHANGED", 409);
        var responses = List.of(controller.rejection(failure, request), controller.invalidRequest(request),
                attachments.tooLarge(request));
        assertThat(responses).extracting(response -> response.getStatusCode().value()).containsExactly(409, 400, 413);
        assertThat(responses).extracting(response -> response.getBody().getCode())
                .containsExactly(failure.getMessage(), "INVALID_REQUEST", "SCRAP_ATTACHMENT_TOO_LARGE");
        assertThat(responses).extracting(response -> response.getBody().getRequestId()).doesNotContainNull();
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        assertThat(controller.rejection(failure, request).getBody().getRequestId()).isEqualTo(id);
        assertThat(controller.invalidRequest(request).getBody().getRequestId()).isEqualTo(id);
        assertThat(attachments.race(request).getBody().getRequestId()).isEqualTo(id);
    }
}
