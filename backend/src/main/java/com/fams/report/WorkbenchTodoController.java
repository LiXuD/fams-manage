package com.fams.report;

import com.fams.auth.RequisitionActorContext;
import com.fams.product.contract.model.ErrorResponse;

import jakarta.servlet.http.HttpServletRequest;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.context.annotation.Profile;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@Profile("fams-product")
@Validated
class WorkbenchTodoController {
    private final RequisitionActorContext actors;
    private final WorkbenchTodoService todos;
    private final WorkbenchApprovalService approvals;
    private final WorkbenchExecutionService execution;

    WorkbenchTodoController(RequisitionActorContext actors, WorkbenchTodoService todos,
            WorkbenchApprovalService approvals, WorkbenchExecutionService execution) {
        this.actors = actors;
        this.todos = todos;
        this.approvals = approvals;
        this.execution = execution;
    }

    @ExceptionHandler(WorkbenchTodoService.Forbidden.class)
    ResponseEntity<ErrorResponse> forbidden(HttpServletRequest request) {
        UUID id = request.getAttribute("fams.request.id") instanceof UUID value ? value : UUID.randomUUID();
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse("WORKBENCH_SCOPE_FORBIDDEN", "Workbench scope is forbidden.", id, Map.of()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> invalidFilter(HttpServletRequest request) {
        UUID id = request.getAttribute("fams.request.id") instanceof UUID value ? value : UUID.randomUUID();
        return ResponseEntity.badRequest()
                .body(new ErrorResponse("INVALID_REQUEST", "Invalid workbench filter.", id, Map.of()));
    }

    @GetMapping("/api/v1/workbench/todos")
    ResponseEntity<WorkbenchTodoService.Page> list(@RequestParam WorkbenchTodoService.Scope scope,
            @RequestParam(required = false) @Pattern(regexp = "[A-Z][A-Z0-9_]{0,39}") String stage,
            @RequestParam(required = false) @Positive Long before,
            @RequestParam(required = false) @Positive Long processorAccountId,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(todos.list(actors.capture(), scope, stage, before, pageSize, processorAccountId));
    }

    @GetMapping("/api/v1/workbench/approvals")
    ResponseEntity<WorkbenchApprovalService.Page> listApprovals(
            @RequestParam(defaultValue = "PENDING") WorkbenchApprovalService.Queue queue,
            @RequestParam(required = false) WorkbenchApprovalService.BusinessType businessType,
            @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(approvals.list(actors.capture(), queue, businessType, page, pageSize));
    }

    @GetMapping("/api/v1/workbench/execution")
    ResponseEntity<WorkbenchExecutionService.Page> listExecution(
            @RequestParam(defaultValue = "UNCLAIMED") WorkbenchExecutionService.Queue queue,
            @RequestParam(required = false) WorkbenchExecutionService.BusinessType businessType,
            @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(execution.list(actors.capture(), queue, businessType, page, pageSize));
    }

    @GetMapping("/api/v1/workbench/execution/scrap-corrections/{correctionId}")
    ResponseEntity<WorkbenchExecutionService.ScrapCorrection> readScrapCorrection(
            @PathVariable @Positive long correctionId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(execution.scrapCorrection(actors.capture(), correctionId));
    }

    @ExceptionHandler(WorkbenchExecutionService.CorrectionUnavailable.class)
    ResponseEntity<ErrorResponse> correctionUnavailable(HttpServletRequest request) {
        UUID id = request.getAttribute("fams.request.id") instanceof UUID value ? value : UUID.randomUUID();
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("EXECUTION_CORRECTION_UNAVAILABLE", "No approved scrap correction.", id, Map.of()));
    }

    @GetMapping("/api/v1/workbench/execution/proxy-confirmations/{confirmationId}")
    ResponseEntity<WorkbenchExecutionService.ProxyExecution> readProxyExecution(
            @PathVariable @Positive long confirmationId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(execution.proxyExecution(actors.capture(), confirmationId));
    }

    @ExceptionHandler(WorkbenchExecutionService.ProxyExecutionUnavailable.class)
    ResponseEntity<ErrorResponse> proxyExecutionUnavailable(HttpServletRequest request) {
        UUID id = request.getAttribute("fams.request.id") instanceof UUID value ? value : UUID.randomUUID();
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse(
                "EXECUTION_PROXY_UNAVAILABLE", "No approved proxy confirmation.", id, Map.of()));
    }

    @PostMapping("/api/v1/workbench/execution/{businessType}/{businessId}/assistance")
    ResponseEntity<Void> requestExecutionAssistance(@PathVariable WorkbenchExecutionService.BusinessType businessType,
            @PathVariable @Positive long businessId, @RequestParam @Positive long processorAccountId) {
        execution.requestAssistance(actors.capture(), businessType, businessId, processorAccountId);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(WorkbenchExecutionService.AssistanceUnavailable.class)
    ResponseEntity<ErrorResponse> assistanceUnavailable(HttpServletRequest request) {
        UUID id = request.getAttribute("fams.request.id") instanceof UUID value ? value : UUID.randomUUID();
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("EXECUTION_ASSISTANCE_UNAVAILABLE",
                        "The request was not saved because the execution is no longer eligible.", id, Map.of()));
    }

    @PostMapping({"/api/v1/asset-lookup/assistance", "/api/v1/mini/asset-lookup/assistance"})
    ResponseEntity<Void> requestAssetAssistance(@Valid @RequestBody AssetAssistanceRequest request) {
        execution.requestAssetAssistance(actors.capture(), request.assetCode().strip());
        return ResponseEntity.noContent().build();
    }

    record AssetAssistanceRequest(@NotBlank @Size(max = 128) String assetCode) {}

    @PutMapping("/api/v1/workbench/execution-assistance/{todoId}/resolved")
    ResponseEntity<Void> resolveAssistance(@PathVariable @Positive long todoId) {
        execution.resolveAssistance(actors.capture(), todoId);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(WorkbenchExecutionService.AssetAssistanceUnavailable.class)
    ResponseEntity<ErrorResponse> assetAssistanceUnavailable(HttpServletRequest request) {
        UUID id = request.getAttribute("fams.request.id") instanceof UUID value ? value : UUID.randomUUID();
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("ASSET_ASSISTANCE_UNAVAILABLE", "No eligible assistance request.", id, Map.of()));
    }
}
