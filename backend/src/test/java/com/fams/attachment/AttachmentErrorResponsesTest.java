package com.fams.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

class AttachmentErrorResponsesTest {
    private final AttachmentErrorResponses responses = new AttachmentErrorResponses() { };
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void responsesKeepCorrelationAndHidePrivateStorageDetails() {
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        var unavailable = responses.unavailable(new IOException("private-test-path"), request);
        assertEquals(503, unavailable.getStatusCode().value());
        var body = unavailable.getBody();
        assertNotNull(body);
        assertEquals(id, body.getRequestId());
        assertEquals("ATTACHMENT_STORAGE_UNAVAILABLE", body.getCode());
        assertFalse(body.getMessage().contains("private-test-path"));
        assertEquals(400, responses.badParameters(new IllegalArgumentException(), request).getStatusCode().value());
        assertEquals(400, responses.invalid(new IllegalArgumentException(), request).getStatusCode().value());
        assertEquals(409, responses.conflict(new AttachmentUploadConflict(), request).getStatusCode().value());
        assertEquals(413, responses.tooLarge(new MaxUploadSizeExceededException(1L), request).getStatusCode().value());
    }

    @Test
    void domainRejectionKeepsItsCodeAndGetsAFallbackRequestId() {
        var denied = responses.access(new AttachmentAccessFailure(403, "ATTACHMENT_FORBIDDEN"), request);
        assertEquals(403, denied.getStatusCode().value());
        var body = denied.getBody();
        assertNotNull(body);
        assertEquals("ATTACHMENT_FORBIDDEN", body.getCode());
        assertNotNull(body.getRequestId());
    }
}
