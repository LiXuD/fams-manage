package com.fams.inbound;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fams.attachment.AttachmentReadService.ListedAttachment;
import com.fams.requisition.ProxyConfirmationViews;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AttachmentProjectionContractTest {
    @Test
    void bothApiProjectionsRetainTheOriginalNullsAndRevisionChain() {
        var json = new ObjectMapper();
        var source = new ListedAttachment("101", "part.jpg", "image/jpeg", 99L, "CLEAN", 3L,
                "2026-12-20T04:05:06Z", 2L, "100", "correction", null);
        var inbound = InboundViews.attachmentEvidence(source);
        var proxy = ProxyConfirmationViews.attachmentEvidence(source);
        assertEquals(InboundViews.AttachmentEvidence.class, inbound.getClass());
        assertEquals(ProxyConfirmationViews.AttachmentEvidence.class, proxy.getClass());
        assertEquals(json.writeValueAsString(source), json.writeValueAsString(inbound));
        assertEquals(json.writeValueAsString(source), json.writeValueAsString(proxy));
    }
}
