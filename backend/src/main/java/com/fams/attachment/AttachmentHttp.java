package com.fams.attachment;

import com.fams.auth.RequisitionActorContext.Actor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Resource handling for photo endpoints. The calling domain enforces access and grant scope. */
public final class AttachmentHttp {
    private AttachmentHttp() { }

    @FunctionalInterface
    public interface Upload<T> {
        T receive(Actor actor, long id, long version, UUID key, String filename, String contentType,
                InputStream content) throws IOException;
    }

    public static <T> T upload(Actor actor, long id, long version, UUID key, MultipartFile file, Upload<T> receiver)
            throws IOException {
        // 阿里规约 02-(二)6：业务处理失败时也关闭请求文件流。
        try (var content = file.getInputStream()) {
            return receiver.receive(actor, id, version, key, file.getOriginalFilename(), file.getContentType(), content);
        }
    }

    public static ResponseEntity<byte[]> download(AttachmentReadService.Content content) {
        byte[] bytes = content.bytes();
        var disposition = ContentDisposition.attachment()
                .filename(content.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.mime()))
                .contentLength(bytes.length)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(bytes);
    }
}
