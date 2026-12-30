package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fams.asset.AssetHandoverPort;
import com.fams.auth.RequisitionActorContext;
import java.io.InputStream;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

class ScrapUploadDeclarationTest {
    private final ScrapAttachmentService photos = mock(ScrapAttachmentService.class);
    private final ScrapAttachmentController controller =
            new ScrapAttachmentController(photos, mock(RequisitionActorContext.class));
    private final UUID key = UUID.randomUUID();

    @Test
    void incompleteInconsistentOrUnsafeDeclarationsNeverReachIntake() {
        reject(null, "image/png");
        reject("", "image/png");
        reject("a".repeat(256), "image/png");
        reject("dir/file", "image/png");
        reject("dir\\file", "image/png");
        reject("a\nb", "image/png");
        reject("a", null);
        reject("a", "text/plain");
        reject("a", "application/pdf");
        verifyNoInteractions(photos);
    }

    private void reject(String name, String mime) {
        var failure = assertThrows(AssetHandoverPort.Failure.class, () ->
                controller.upload(1, "PHOTO", 0, key, name, mime, part("image/png")));
        assertThat(failure.status()).isEqualTo(422);
        assertThat(failure).hasMessage("SCRAP_ATTACHMENT_INVALID");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"application/octet-stream", "image/png"})
    void opaqueOrMatchingPartUsesDeclaredLabels(String mime) throws Exception {
        String name = "x".repeat(251) + ".png";
        controller.upload(1, "PHOTO", 0, key, name, "image/png", part(mime));
        verify(photos).upload(any(), eq(1L), eq("PHOTO"), eq(0L), eq(key), eq(name), eq("image/png"),
                any(InputStream.class));
    }

    private MockMultipartFile part(String mime) {
        return new MockMultipartFile("file", "opaque", mime, new byte[] {1});
    }
}
