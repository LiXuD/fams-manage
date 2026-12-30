package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentRegistry;
import com.fams.auth.Role;
import com.fams.auth.ScrapSensitiveAccess;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ScrapAttachmentPolicyTest extends ScrapReviewFixture {
    private final AttachmentRegistry registry = mock(AttachmentRegistry.class);
    private final ScrapAttachmentTransactions attachments = new ScrapAttachmentTransactions(db, reviews, actors,
            mock(ScrapReadService.class), mock(ScrapSensitiveAccess.class), registry, json, clock);

    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "[]", "[\"valid\",12]", "[\"valid\",\"  \"]"})
    void malformedEvidenceListNeverReturnsPartialSelection(String values) {
        var snapshot = "{\"facts\":{\"evidenceObjectIds\":" + values + "}}";
        when(db.queryForList(contains("SELECT completion_snapshot_json"), eq(String.class), eq(1L)))
                .thenReturn(List.of(snapshot));
        assertThat(attachments.completionSelection(1)).isEmpty();
    }

    @Test
    void missingRequestAndUnknownKindAreRejectedBeforeRegistration() {
        reject("SCRAP_NOT_FOUND", () -> attachments.uploader(actor, 1, "request"));
        request("STANDALONE", "EXECUTED", 5L, "{}");
        reject("SCRAP_ATTACHMENT_KIND_INVALID", () -> attachments.uploader(actor, 1, "other"));
        verifyNoInteractions(registry);
    }

    @Test
    void dispositionUploadRequiresWarehouseRoleAndCurrentProcessor() {
        request("STANDALONE", "EXECUTED", 5L, "{}");
        reject("SCRAP_PROCESSOR_REQUIRED", () -> attachments.uploader(actor, 1, "disposition"));
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        reject("SCRAP_PROCESSOR_REQUIRED", () -> attachments.uploader(actor, 1, "disposition"));
        when(reviews.lockDisposition(1)).thenReturn(new ScrapReviewRepository.Disposition(8, "PENDING_DISPOSITION", 2));
        reject("SCRAP_PROCESSOR_REQUIRED", () -> attachments.uploader(actor, 1, "disposition"));
        assertThat(attachments.capabilities(actor, 1).canUploadDisposition()).isFalse();
        when(reviews.lockDisposition(1)).thenReturn(new ScrapReviewRepository.Disposition(5, "DISPOSED", 3));
        assertThat(attachments.capabilities(actor, 1).canUploadDisposition()).isFalse();
        verifyNoInteractions(registry);
    }
}
