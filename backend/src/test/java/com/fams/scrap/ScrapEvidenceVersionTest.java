package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentFormat;
import com.fams.attachment.AttachmentIntake;
import com.fams.attachment.AttachmentRegistry;
import com.fams.attachment.AttachmentStorage;
import com.fams.attachment.MalwareScanner;
import com.fams.auth.Role;
import com.fams.repair.RepairFactoryService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;

class ScrapEvidenceVersionTest extends ScrapReviewFixture {
    private final AttachmentRegistry registry = mock(AttachmentRegistry.class);
    private final ScrapAttachmentTransactions attachments =
            new ScrapAttachmentTransactions(db, reviews, actors, null, null, registry, json, clock);

    @Test
    void activeBusinessLockIsRequiredBeforeRegisteringRequestPhoto() {
        when(current.id()).thenReturn(3L);
        request("STANDALONE", "PENDING_ADMIN_DECISION", null, "{}");
        reject("SCRAP_REQUEST_CHANGED", () -> upload("request", 9));
        verifyNoInteractions(registry, db);
    }

    @Test
    void dispositionPhotoRequiresCurrentPendingVersionAndExecutedRequest() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(reviews.lockDisposition(1)).thenReturn(new ScrapReviewRepository.Disposition(5, "PENDING_DISPOSITION", 3));
        request("STANDALONE", "PROCESSING", 5L, "{}");
        reject("SCRAP_DISPOSITION_CHANGED", () -> upload("disposition", 3));
        request("STANDALONE", "EXECUTED", 5L, "{}");
        when(reviews.lockPendingDispositionVersion(1)).thenReturn(null, 4L);
        reject("SCRAP_DISPOSITION_CHANGED", () -> upload("disposition", 3));
        reject("SCRAP_DISPOSITION_CHANGED", () -> upload("disposition", 3));
        verifyNoInteractions(registry, db);
    }

    private void upload(String kind, long version) {
        var file = new AttachmentStorage.StoredFile(key, 100, "a".repeat(64));
        var attachment = new AttachmentIntake.QuarantinedAttachment(file, AttachmentFormat.PNG, MalwareScanner.Result.CLEAN);
        attachments.register(actor, 1, kind, version, key, "photo.png", attachment);
    }

    @Test
    void factoryProofRequiresMatchingReplacementAndLiveRepairConfirmation() {
        var row = mock(ScrapReviewRepository.Request.class);
        when(row.sourceBusinessId()).thenReturn(4L);
        when(row.assetId()).thenReturn(2L);
        when(row.sourceItemId()).thenReturn(null);
        var context = new RepairFactoryService.ScrapEvidence(5, 6, 7, "回收", "厂家", EXECUTED, NOW, 3, "[]");
        var proof = json.createObjectNode();
        assertThat(factoryEvidence(row, proof)).isNull();
        proof.set("context", json.valueToTree(context));
        assertThat(factoryEvidence(row, proof)).isNull();
        when(row.sourceItemId()).thenReturn(9L);
        assertThat(factoryEvidence(row, proof)).isNull();
        when(row.sourceItemId()).thenReturn(7L);
        assertThat(factoryEvidence(row, proof)).isNull();
        when(repairs.matchesFactoryScrapEvidence(4, 2, context)).thenReturn(true);
        assertThat(factoryEvidence(row, proof)).isEqualTo(context);
    }

    private RepairFactoryService.ScrapEvidence factoryEvidence(ScrapReviewRepository.Request row, JsonNode proof) {
        return ReflectionTestUtils.invokeMethod(service, "factoryEvidence", row, proof);
    }
}
