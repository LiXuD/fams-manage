package com.fams.report;

import com.fams.auth.AssetActorContext;
import com.fams.contract.ResponseFormat;
import com.fams.product.contract.model.ErrorResponse;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@Profile("fams-product")
@RequestMapping("/api/v1/operations-reports")
class RepairOperationsReportController {
    private final AssetActorContext actors;
    private final RepairOperationsReportService reports;

    RepairOperationsReportController(AssetActorContext actors, RepairOperationsReportService reports) {
        this.actors = actors;
        this.reports = reports;
    }

    @GetMapping("/repair-operations")
    ResponseEntity<RepairOperationsReportService.Page> list(NativeWebRequest request,
            @Valid @ModelAttribute Filters filters,
            @RequestParam(required = false) @Positive Long before,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize)
            throws HttpMediaTypeNotAcceptableException {
        actors.requireAssetAdmin();
        var filter = filters.toFilter();
        if (!filter.valid()) {
            return ResponseEntity.badRequest().build();
        }
        var format = ResponseFormat.select(request);
        var page = reports.list(filter, before, pageSize);
        if (page.totals().confirmedCostCount() == null && !format.equals(ResponseFormat.V11)) {
            // A mandatory integer cannot represent a withheld count. Never substitute a fabricated zero.
            throw new CostCountWithheld();
        }
        return ResponseEntity.ok().varyBy(HttpHeaders.ACCEPT).contentType(format)
                .header(HttpHeaders.CACHE_CONTROL, "no-store").body(page);
    }

    private static final class CostCountWithheld extends RuntimeException {}

    @ExceptionHandler(CostCountWithheld.class)
    ResponseEntity<ErrorResponse> forbidden(HttpServletRequest request) {
        UUID id = request.getAttribute("fams.request.id") instanceof UUID value ? value : UUID.randomUUID();
        return ResponseEntity.status(403).varyBy(HttpHeaders.ACCEPT).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ErrorResponse("AUTH_FORBIDDEN", "Repair cost access is required for this format.",
                        id, Map.of()));
    }

    @GetMapping("/repair-operations.csv")
    ResponseEntity<String> export(@Valid @ModelAttribute Filters filters) {
        var actor = actors.requireAssetAdmin();
        var filter = filters.toFilter();
        if (!filter.valid()) {
            return ResponseEntity.badRequest().build();
        }
        return ReportCsvExport.csv("repair-operations.csv",
                () -> reports.export(actor, filter),
                RepairOperationsReportService.ExportLimit.class::isInstance);
    }

    public record Filters(@NotNull RepairOperationsReportService.Kind kind,
                          @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                          @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toExclusive,
                          @Positive Long assetId) {
        RepairOperationsReportService.Filter toFilter() {
            return new RepairOperationsReportService.Filter(kind, from, toExclusive, assetId);
        }
    }
}
