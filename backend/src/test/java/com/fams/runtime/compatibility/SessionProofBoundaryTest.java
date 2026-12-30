package com.fams.runtime.compatibility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SessionProofBoundaryTest {
    @Test
    void readingNeverCreatesSessionAndRequiresNonblankStringProof() {
        var controller = new RuntimeCompatibilityController(null);
        var request = new MockHttpServletRequest();
        assertThrows(RuntimeSessionUnavailableException.class, () -> controller.getSessionProof(request));
        assertThat(request.getSession(false)).isNull();
        var session = request.getSession();
        for (Object invalid : new Object[] {42, " "}) {
            session.setAttribute("d6-02b-session-proof", invalid);
            assertThrows(RuntimeSessionUnavailableException.class, () -> controller.getSessionProof(request));
        }
        session.setAttribute("d6-02b-session-proof", "test-proof");
        assertThat(controller.getSessionProof(request).getBody().proofValue()).isEqualTo("test-proof");
    }
}
