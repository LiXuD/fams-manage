package com.fams.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fams.auth.RequisitionActorContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class WorkbenchFailureResponseTest {
    private final WorkbenchTodoController controller = new WorkbenchTodoController(mock(RequisitionActorContext.class),
            mock(WorkbenchTodoService.class), mock(WorkbenchApprovalService.class), mock(WorkbenchExecutionService.class));

    @Test
    void invalidRequestAttributeNeverLeaksIntoErrorResponse() {
        var request = new MockHttpServletRequest();
        request.setAttribute("fams.request.id", "legacy-id");
        var responses = List.of(controller.forbidden(request), controller.invalidFilter(request),
                controller.correctionUnavailable(request), controller.proxyExecutionUnavailable(request),
                controller.assistanceUnavailable(request), controller.assetAssistanceUnavailable(request));
        assertThat(responses).extracting(response -> response.getStatusCode().value())
                .containsExactly(403, 400, 404, 404, 409, 404);
        assertThat(responses).extracting(response -> response.getBody().getRequestId()).doesNotContainNull();

        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        assertThat(controller.forbidden(request).getBody().getRequestId()).isEqualTo(id);
    }
}
