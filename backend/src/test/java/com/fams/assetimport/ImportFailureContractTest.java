package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

class ImportFailureContractTest {
    private final AssetImportErrorHandler handler = new AssetImportErrorHandler();
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @ParameterizedTest
    @CsvSource({"NOT_FOUND,404", "WINDOW_NOT_FOUND,404", "REVIEW_NOT_FOUND,404", "ROLLBACK_NOT_FOUND,404",
            "UPLOAD_CONFLICT,409", "LOCKED,409", "VERSION_CONFLICT,409", "WINDOW_OPEN,409", "WINDOW_CLOSED,409",
            "NOT_READY,409", "REVIEW_LOCKED,409", "ROLLBACK_NOT_PUBLISHED,409", "ROLLBACK_LOCKED,409",
            "ROLLBACK_DOWNSTREAM,409"})
    void mapsStateToStatusAndPreservesCorrelationId(String suffix, int status) {
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        String code = "ASSET_IMPORT_" + suffix;
        var response = handler.conflict(new IllegalStateException(code), request);
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        assertThat(response.getBody().getRequestId()).isEqualTo(id);
        assertThat(response.getBody().getCode()).isEqualTo(code);
    }

    @Test
    void unexpectedMessagesAreNotExposed() {
        var response = handler.conflict(new IllegalStateException("unexpected state"), request);
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().getCode()).isEqualTo("ASSET_IMPORT_INTERNAL");
        assertThat(response.getBody().getRequestId()).isNotNull();
        assertThat(handler.invalid(new IllegalArgumentException(), request).getBody().getCode())
                .isEqualTo("ASSET_IMPORT_REQUEST_INVALID");
        assertThat(handler.invalid(new IllegalArgumentException("unexpected input"), request).getBody().getCode())
                .isEqualTo("ASSET_IMPORT_REQUEST_INVALID");
    }
}
