package com.fams.assetimport;

import com.fams.auth.AssetActorContext;
import com.fams.auth.RequisitionActorContext;
import com.fams.product.contract.model.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@Profile("fams-product")
@RestController
@RequestMapping("/api/v1/asset-import-issues")
class InitialImportIssueController {
    private final InitialImportIssueService issues;
    private final AssetActorContext actors;
    private final RequisitionActorContext identities;

    InitialImportIssueController(InitialImportIssueService issues, AssetActorContext actors,
                                 RequisitionActorContext identities) {
        this.issues = issues;
        this.actors = actors;
        this.identities = identities;
    }

    @GetMapping
    InitialImportIssueService.Page list(
            @RequestParam(required = false) UUID batchId,
            @RequestParam(required = false) Integer sheetRow,
            @RequestParam(required = false) String missingColumn,
            @RequestParam(required = false) Long operatorId,
            @RequestParam(required = false) Instant firstSeenFrom,
            @RequestParam(required = false) Instant firstSeenBefore,
            @RequestParam(required = false) Integer minimumAgeDays,
            @RequestParam(defaultValue = "false") boolean overdue,
            @RequestParam(defaultValue = "1") int page) {
        actors.requireAssetAdmin();
        return issues.list(new InitialImportIssueService.Filters(batchId, sheetRow, missingColumn, operatorId,
                firstSeenFrom, firstSeenBefore, minimumAgeDays, overdue, page), null);
    }

    @GetMapping("/mine")
    InitialImportIssueService.Page mine(
            @RequestParam(required = false) UUID batchId,
            @RequestParam(required = false) Integer sheetRow,
            @RequestParam(required = false) String missingColumn,
            @RequestParam(required = false) Instant firstSeenFrom,
            @RequestParam(required = false) Instant firstSeenBefore,
            @RequestParam(required = false) Integer minimumAgeDays,
            @RequestParam(defaultValue = "false") boolean overdue,
            @RequestParam(defaultValue = "1") int page) {
        long operatorId = actors.requireWarehouseOperator().id();
        return issues.list(new InitialImportIssueService.Filters(batchId, sheetRow, missingColumn, null,
                firstSeenFrom, firstSeenBefore, minimumAgeDays, overdue, page), operatorId);
    }

    @PostMapping("/{issueId}/follow-ups")
    InitialImportIssueService.FollowUpReceipt followUp(
            @PathVariable long issueId, @RequestHeader("If-Match-Version") long expectedVersion,
            @RequestBody InitialImportIssueService.FollowUpRequest command) {
        actors.requireAssetAdmin();
        return issues.followUp(identities.capture(), issueId, expectedVersion, command);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ErrorResponse> rejected(ResponseStatusException failure, HttpServletRequest request) {
        return ResponseEntity.status(failure.getStatusCode()).body(error(failure.getReason(), request));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ErrorResponse> invalid(HttpServletRequest request) {
        return ResponseEntity.badRequest().body(error("ASSET_IMPORT_REQUEST_INVALID", request));
    }

    private ErrorResponse error(String code, HttpServletRequest request) {
        Object requestId = request.getAttribute("fams.request.id");
        UUID id = requestId instanceof UUID uuid ? uuid : UUID.randomUUID();
        return new ErrorResponse(code, code, id, Map.of());
    }
}
