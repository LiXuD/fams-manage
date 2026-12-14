package com.fams.asset;

import com.fams.auth.AssetActorContext;
import com.fams.auth.RequisitionActorContext;
import com.fams.product.contract.model.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Profile("fams-product")
@Validated
@RestController
@RequestMapping("/api/v1")
class AssetRelatedRecordsController {
    private final AssetActorContext assetActors;
    private final RequisitionActorContext actors;
    private final AssetRelatedRecords records;

    AssetRelatedRecordsController(AssetActorContext assetActors, RequisitionActorContext actors,
            AssetRelatedRecords records) {
        this.assetActors = assetActors;
        this.actors = actors;
        this.records = records;
    }

    @GetMapping("/assets/{assetId}/related-records")
    AssetRelatedRecords.Page list(@PathVariable @Positive long assetId,
            @RequestParam AssetRelatedRecords.Section section,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int pageSize) {
        return records.list(assetActors.requireRead(), actors.capture(), assetId, section, page, pageSize);
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    ResponseEntity<ErrorResponse> invalidParameters(HttpServletRequest request) {
        Object value = request.getAttribute("fams.request.id");
        UUID requestId = value instanceof UUID id ? id : UUID.randomUUID();
        return ResponseEntity.badRequest().body(new ErrorResponse(
                "INVALID_REQUEST", "Asset record query parameters are invalid.", requestId, Map.of()));
    }
}
