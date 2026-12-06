package com.fams.asset;

import com.fams.attachment.AttachmentAccessFailure;
import com.fams.attachment.AttachmentReadService;
import com.fams.attachment.AttachmentRegistry;
import com.fams.attachment.AttachmentUploadConflict;
import com.fams.attachment.AttachmentUploadKeys;
import com.fams.attachment.AttachmentUploadService;
import com.fams.attachment.AttachmentWriter;
import com.fams.auth.AttachmentActorContext;
import com.fams.product.contract.model.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Positive;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestController
@Validated
@Profile("fams-product")
@ConditionalOnProperty(name = "fams.attachments.quarantine-root")
@RequestMapping("/api/v1/assets/{assetId}/attachments")
class AssetAttachmentController {
    record Page(List<AttachmentReadService.ListedAttachment> items) {}
    record Uploaded(String objectId, String scanStatus, long assetVersion) {}

    private final AttachmentReadService reads;
    private final AttachmentUploadService uploads;
    private final AttachmentUploadKeys keys;

    AssetAttachmentController(AttachmentReadService reads, AttachmentWriter writer, AttachmentRegistry registry,
            AttachmentActorContext actors, AssetAttachmentPort assetPort, AttachmentUploadKeys keys) {
        this.reads = reads;
        this.uploads = new AttachmentUploadService(writer, registry, actors, assetPort);
        this.keys = keys;
    }

    @GetMapping
    Page list(@PathVariable @Positive long assetId) {
        return new Page(reads.list(AssetAttachmentPort.SCOPE, assetId));
    }

    @PostMapping(consumes = "multipart/form-data")
    ResponseEntity<Uploaded> upload(@PathVariable @Positive long assetId,
            @RequestHeader("Idempotency-Key") String key, @RequestHeader("If-Match-Version") long version,
            @RequestPart("file") MultipartFile file) throws IOException {
        try (var source = file.getInputStream()) {
            var result = uploads.uploadIdempotent(keys, key, assetId, version,
                    file.getOriginalFilename(), file.getContentType(), source);
            return ResponseEntity.status(201).body(new Uploaded(
                    result.file().id().toString(), result.scanResult().name(), version + 1));
        }
    }

    @ExceptionHandler(AttachmentAccessFailure.class)
    ResponseEntity<ErrorResponse> access(AttachmentAccessFailure failure, HttpServletRequest request) {
        return failure(failure.status(), failure.code(), "The attachment is not available.", request);
    }

    @ExceptionHandler(AttachmentUploadConflict.class)
    ResponseEntity<ErrorResponse> duplicate(HttpServletRequest request) {
        return failure(409, "ATTACHMENT_IDEMPOTENCY_CONFLICT", "The key is already in use.", request);
    }

    @ExceptionHandler({IllegalArgumentException.class, MissingRequestHeaderException.class,
            MethodArgumentTypeMismatchException.class, MissingServletRequestPartException.class})
    ResponseEntity<ErrorResponse> invalid(HttpServletRequest request) {
        return failure(400, "INVALID_ATTACHMENT", "Attachment format, metadata or quota is invalid.", request);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorResponse> tooLarge(HttpServletRequest request) {
        return failure(413, "ATTACHMENT_TOO_LARGE", "The attachment exceeds the upload limit.", request);
    }

    private ResponseEntity<ErrorResponse> failure(int status, String code, String message,
            HttpServletRequest request) {
        Object value = request.getAttribute("fams.request.id");
        UUID requestId = value instanceof UUID id ? id : UUID.randomUUID();
        return ResponseEntity.status(status).body(new ErrorResponse(code, message, requestId, Map.of()));
    }
}
