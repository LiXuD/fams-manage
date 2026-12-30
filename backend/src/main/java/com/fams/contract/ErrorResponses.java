package com.fams.contract;

import com.fams.product.contract.model.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.UUID;

/** For domain codes that also serve as the public message. Keep human-readable messages separate. */
public final class ErrorResponses {
    private ErrorResponses() { }

    public static ResponseEntity<ErrorResponse> response(int status, String code, HttpServletRequest request) {
        return response(status, code, Map.of(), request);
    }

    public static ResponseEntity<ErrorResponse> response(int status, String code,
            Map<String, String> fields, HttpServletRequest request) {
        UUID id = request.getAttribute("fams.request.id") instanceof UUID value ? value : UUID.randomUUID();
        return ResponseEntity.status(status).body(new ErrorResponse(code, code, id, fields));
    }
}
