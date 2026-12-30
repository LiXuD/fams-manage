package com.fams.targetchange;

import static com.fams.contract.ErrorResponses.response;

import com.fams.product.contract.model.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Profile("fams-product")
@Order(-2)
@RestControllerAdvice(basePackages = "com.fams.targetchange")
class TargetChangeErrorHandler {
    private static final Logger LOG = LoggerFactory.getLogger(TargetChangeErrorHandler.class);

    @ExceptionHandler(TargetChangeFailure.class)
    ResponseEntity<ErrorResponse> failure(TargetChangeFailure error, HttpServletRequest request) {
        LOG.warn("Target change rejected: path={} code={} status={}", request.getRequestURI(),
                error.getMessage(), error.status());
        return response(error.status(), error.getMessage(), request);
    }
    @ExceptionHandler({DataIntegrityViolationException.class, CannotAcquireLockException.class})
    ResponseEntity<ErrorResponse> conflict(RuntimeException error, HttpServletRequest request) {
        LOG.warn("Target change write conflict: path={}", request.getRequestURI());
        return response(409, "TARGET_CHANGE_WRITE_CONFLICT", request);
    }
}
