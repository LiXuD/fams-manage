package com.fams.attachment;

import com.fams.product.contract.model.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/** Shared exception mapping. Each concrete advice selects its controllers and priority locally. */
public abstract class AttachmentErrorResponses {
    private final Logger log = LoggerFactory.getLogger(getClass());

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    protected ResponseEntity<ErrorResponse> badParameters(Exception error, HttpServletRequest request) {
        return response(400, "INVALID_ATTACHMENT_REQUEST", "Attachment request parameters are invalid", request, error);
    }

    @ExceptionHandler(AttachmentAccessFailure.class)
    protected ResponseEntity<ErrorResponse> access(AttachmentAccessFailure error, HttpServletRequest request) {
        return response(error.status(), error.code(), error.getMessage(), request, error);
    }

    @ExceptionHandler(AttachmentUploadConflict.class)
    protected ResponseEntity<ErrorResponse> conflict(AttachmentUploadConflict error, HttpServletRequest request) {
        return response(409, "ATTACHMENT_IDEMPOTENCY_CONFLICT", error.getMessage(), request, error);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    protected ResponseEntity<ErrorResponse> invalid(IllegalArgumentException error, HttpServletRequest request) {
        return response(400, "INVALID_ATTACHMENT", "Attachment format, metadata or quota is invalid", request, error);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    protected ResponseEntity<ErrorResponse> tooLarge(MaxUploadSizeExceededException error, HttpServletRequest request) {
        return response(413, "ATTACHMENT_TOO_LARGE", "Attachment request exceeds the size limit", request, error);
    }

    @ExceptionHandler(IOException.class)
    protected ResponseEntity<ErrorResponse> unavailable(IOException error, HttpServletRequest request) {
        return response(503, "ATTACHMENT_STORAGE_UNAVAILABLE", "Attachment could not be stored", request, error);
    }

    private ResponseEntity<ErrorResponse> response(int status, String code, String message,
            HttpServletRequest request, Exception error) {
        var id = request.getAttribute("fams.request.id");
        UUID requestId = id instanceof UUID uuid ? uuid : UUID.randomUUID();
        // 阿里规约 04-2：只记录关联 ID 与错误类别，避免输出附件路径和原始异常消息。
        if (status >= 500) {
            log.error("Attachment request failed requestId={} code={} exception={}",
                    requestId, code, error.getClass().getSimpleName());
        } else {
            log.warn("Attachment request rejected requestId={} code={}", requestId, code);
        }
        return ResponseEntity.status(status).body(new ErrorResponse(code, message, requestId, Map.of()));
    }
}
