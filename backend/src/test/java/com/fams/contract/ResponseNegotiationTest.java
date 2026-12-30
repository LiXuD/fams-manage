package com.fams.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.context.request.ServletWebRequest;

class ResponseNegotiationTest {
    @Test
    void ignoreZeroQualityAndPreserveDefaultJsonForWildcards() throws Exception {
        assertThat(select("*/*")).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(select("text/plain, " + ResponseFormat.EXTENDED)).isEqualTo(ResponseFormat.V11);
        assertThat(select(ResponseFormat.EXTENDED + ";q=0, application/json")).isEqualTo(MediaType.APPLICATION_JSON);
        assertThrows(HttpMediaTypeNotAcceptableException.class, () -> select("application/json;q=0"));
        assertThrows(HttpMediaTypeNotAcceptableException.class, () -> select("text/plain"));
    }

    private MediaType select(String accept) throws HttpMediaTypeNotAcceptableException {
        var request = new MockHttpServletRequest();
        request.addHeader("Accept", accept);
        return ResponseFormat.select(new ServletWebRequest(request));
    }

    @Test
    void missingCorrelationIdIsGeneratedWithoutLosingValidationDetails() {
        var request = new MockHttpServletRequest();
        var fields = Map.of("name", "required");
        var error = ErrorResponses.response(400, "INVALID", fields, request);
        assertThat(error.getBody().getRequestId()).isNotNull();
        assertThat(error.getBody().getFieldErrors()).isEqualTo(fields);
        UUID id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        assertThat(ErrorResponses.response(409, "CHANGED", request).getBody().getRequestId()).isEqualTo(id);
    }
}
