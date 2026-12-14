package com.fams.loan;

import com.fams.auth.RequisitionActorContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("fams-product")
@Validated
@RequestMapping({"/api/v1/asset-returns", "/api/v1/mini/asset-returns"})
class AssetReturnController {
    record Proposal(@NotNull @Min(1) Long assetId, @Min(0) long assetVersion,
            @NotBlank @Size(max = 1000) String reason) {}
    record Decision(@NotNull Boolean approved, @NotBlank @Size(max = 1000) String reason) {}
    record Inspection(@NotBlank String result, @Size(max = 256) String observedCode,
            @NotBlank @Size(max = 1000) String reason, Long warehouseId, Long warehouseVersion,
            Long locationId, Long locationVersion, @Min(0) long assetVersion, @Min(0) long lockVersion,
            @Valid @com.fasterxml.jackson.annotation.JsonInclude(
                    com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            MissingLoss missingLoss) {}
    record MissingLoss(@NotNull java.time.Instant lastSeenAt, @NotBlank @Size(max = 500) String lastLocation,
            @NotBlank @Size(min = 10, max = 2000) String circumstances) {}
    record MissingRetry(@Min(0) long assetVersion, @Min(0) long lockVersion, @NotNull @Valid MissingLoss facts) {}

    private final AssetReturnService service;
    private final RequisitionActorContext actors;

    AssetReturnController(AssetReturnService service, RequisitionActorContext actors) {
        this.service = service;
        this.actors = actors;
    }

    @PostMapping("/{id}/missing-loss")
    LoanViews.AssetReturn retryMissingLoss(@PathVariable long id,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody MissingRetry input) {
        return service.retryMissingLoss(actors.capture(), id, version, key, input);
    }

    @GetMapping
    LoanViews.Page<LoanViews.AssetReturn> list(@RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int pageSize) {
        return service.list(actors.capture(), page, pageSize);
    }

    @GetMapping("/eligible-assets")
    LoanViews.Page<LoanViews.ReturnAssetChoice> eligible(@RequestParam(required = false) @Min(1) Long assetId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int pageSize) {
        return service.eligible(actors.capture(), assetId, page, pageSize);
    }

    @GetMapping("/{id}")
    LoanViews.AssetReturnDetail get(@PathVariable long id) { return service.get(actors.capture(), id); }

    @GetMapping("/catalog/{kind}")
    LoanViews.ReturnCatalogPage catalog(@PathVariable String kind,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "200") @Min(1) @Max(200) int pageSize) {
        return service.catalog(actors.capture(), kind, page, pageSize);
    }

    @PostMapping
    LoanViews.AssetReturn propose(@Valid @RequestBody Proposal input,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key) {
        return service.propose(actors.capture(), key, input);
    }

    @PostMapping("/{id}/decision")
    LoanViews.AssetReturn decide(@PathVariable long id,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody Decision input) {
        return service.decide(actors.capture(), id, version, key, input);
    }

    @PostMapping("/{id}/resubmit-loss")
    LoanViews.AssetReturn resubmitLoss(@PathVariable long id,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody Decision input) {
        return service.resubmitLossRecovery(actors.capture(), id, version, key, input.reason());
    }

    @PostMapping("/{id}/claim")
    LoanViews.AssetReturn claim(@PathVariable long id,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key) {
        return service.claim(actors.capture(), id, version, key);
    }

    @PostMapping("/{id}/inspect")
    LoanViews.AssetReturn inspect(@PathVariable long id,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody Inspection input) {
        return service.inspect(actors.capture(), id, version, key, input);
    }
}
