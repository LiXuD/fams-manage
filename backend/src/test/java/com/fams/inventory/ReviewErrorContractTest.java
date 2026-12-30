package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

class ReviewErrorContractTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void allReviewEndpointsRetainConflictFieldsAndUseTypedRequestId(boolean supplied) {
        var request = new MockHttpServletRequest();
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", supplied ? id : "legacy");
        var fields = Map.of("version", "7");
        var conflict = new InventoryReviewConflict("INVENTORY_REVIEW_CONFLICT", fields);
        var responses = List.of(new InventoryReadinessConflictHandler().conflict(conflict, request),
                new InventoryReviewErrorHandler().conflict(conflict, request),
                new InventorySealConflictHandler().conflict(conflict, request),
                new InventoryLateConflictHandler().conflict(conflict, request));
        assertThat(responses).allSatisfy(response -> {
            assertThat(response.getStatusCode().value()).isEqualTo(409);
            var body = response.getBody();
            assertThat(body.getCode()).isEqualTo(conflict.getMessage());
            assertThat(body.getFieldErrors()).isEqualTo(fields);
            assertThat(body.getRequestId()).isNotNull();
            if (supplied) {
                assertThat(body.getRequestId()).isEqualTo(id);
            }
        });
    }
}
