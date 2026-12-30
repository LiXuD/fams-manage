package com.fams.attachment;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext.Actor;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.MultipartFile;

class AttachmentHttpAdapterTest {
    @Test
    void domainFailureClosesTheOriginalStream() throws IOException {
        var file = mock(MultipartFile.class);
        var stream = mock(InputStream.class);
        when(file.getInputStream()).thenReturn(stream);
        var actor = mock(Actor.class);
        var key = UUID.randomUUID();
        assertThrows(IOException.class, () -> AttachmentHttp.upload(actor, 1L, 2L, key, file,
                (caller, id, version, identity, filename, type, bytes) -> {
                    assertEquals(key, identity);
                    assertEquals(2L, version);
                    throw new IOException("fixture");
                }));
        verify(stream).close();
    }

    @Test
    void contentIsDownloadOnlyAndNeverCached() {
        byte[] bytes = {1, 2, 3};
        var response = AttachmentHttp.download(new AttachmentReadService.Content("测试.png", "image/png", bytes));
        var headers = response.getHeaders();
        assertEquals("测试.png", headers.getContentDisposition().getFilename());
        assertTrue(headers.getContentDisposition().isAttachment());
        assertEquals("no-store", headers.getCacheControl());
        assertEquals("nosniff", headers.getFirst("X-Content-Type-Options"));
        assertEquals(bytes.length, headers.getContentLength());
        assertArrayEquals(bytes, response.getBody());
    }
}
