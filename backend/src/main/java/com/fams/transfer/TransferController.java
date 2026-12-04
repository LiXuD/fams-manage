package com.fams.transfer;

import com.fams.asset.AssetTransferPort;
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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@RestController
@Profile("fams-product")
@Validated
@RequestMapping({"/api/v1/transfers", "/api/v1/mini/transfers"})
class TransferController {
    record Item(
            @Min(1) long assetId,
            @Min(0) long assetVersion,
            @NotNull @Valid AssetTransferPort.Target target) {}

    record Draft(
            @NotBlank @Size(max = 1000) String reason,
            @NotNull @Size(min = 1, max = 200) List<@Valid Item> items) {}

    record Decision(@NotNull Boolean approved, @NotBlank @Size(max = 1000) String reason) {}

    record Physical(
            @NotBlank @Size(max = 256) String observedCode,
            @NotBlank @Size(max = 500) String destination,
            @NotBlank @Size(max = 1000) String evidence,
            @Min(0) long itemVersion,
            @Size(max = 200) String actualReceiver,
            Instant receivedAt,
            Boolean physicalReturned) {}

    record Receipt(
            @NotBlank @Size(max = 128) String grant,
            @NotBlank @Size(max = 256) String observedCode,
            @NotNull Boolean physicalChecked,
            @Size(max = 1000) String reason) {}

    record ReassignmentItem(@Min(1) long id, @Min(0) long version,
            @NotBlank String status, @Min(0) long lockVersion) {}

    record Unavailability(@NotNull @Min(0) Long ownershipVersion, @NotBlank @Size(max = 1000) String reason) {}

    record Reassignment(
            @Min(1) long processorAccountId, @Min(0) long ownershipVersion,
            @NotBlank @Size(max = 1000) String reason,
            @NotBlank @Size(max = 1000) String evidence,
            @NotNull Boolean unsynchronizedResultsChecked,
            @NotNull @Size(min = 1, max = 200) List<@NotNull @Valid ReassignmentItem> items) {
        Reassignment { items = items == null ? null : Collections.unmodifiableList(new ArrayList<>(items)); }
    }

    private final TransferService service;
    private final RequisitionActorContext actors;

    TransferController(TransferService service, RequisitionActorContext actors) {
        this.service = service;
        this.actors = actors;
    }

    @GetMapping
    TransferViews.Page<TransferViews.Summary> list(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int pageSize) {
        return service.list(actors.capture(), page, pageSize);
    }

    @GetMapping("/{id}")
    TransferViews.Detail get(@PathVariable long id) {
        return service.get(actors.capture(), id);
    }

    @GetMapping("/eligible-assets")
    TransferViews.Page<TransferViews.EligibleAsset> eligible(
            @RequestParam(required = false) @Min(1) Long assetId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int pageSize) {
        return service.eligible(actors.capture(), assetId, page, pageSize);
    }

    @GetMapping("/catalog/{kind}")
    TransferViews.CatalogPage catalog(
            @PathVariable String kind,
            @RequestParam(required = false) Long organizationId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "200") @Min(1) @Max(200) int pageSize) {
        return service.catalog(actors.capture(), kind, organizationId, page, pageSize);
    }

    @GetMapping("/personnel-handover")
    TransferViews.PersonnelHandover personnel(@RequestParam @Min(1) long employeeId) {
        return service.personnel(actors.capture(), employeeId);
    }

    @PostMapping
    TransferViews.Detail create(
            @Valid @RequestBody Draft input,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key) {
        return service.create(actors.capture(), key, input);
    }

    @PostMapping("/{id}/{action:submit|cancel|claim}")
    TransferViews.Detail action(
            @PathVariable long id,
            @PathVariable String action,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key) {
        return service.action(actors.capture(), id, version, key, action);
    }

    @PostMapping("/{id}/decision")
    TransferViews.Detail decide(
            @PathVariable long id,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody Decision input) {
        return service.decide(actors.capture(), id, version, key, input);
    }

    @GetMapping("/{id}/reassignment")
    TransferViews.ReassignmentSnapshot reassignment(@PathVariable @Min(1) long id) {
        return service.reassignment(actors.capture(), id);
    }

    @PostMapping("/{id}/reassignment")
    TransferViews.Detail reassign(
            @PathVariable @Min(1) long id,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody Reassignment input) {
        return service.reassign(actors.capture(), id, version, key, input);
    }

    @PostMapping("/{id}/reassignment/unavailable")
    TransferViews.UnavailableReceipt declareUnavailable(
            @PathVariable @Min(1) long id,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody Unavailability input) {
        return service.declareUnavailable(actors.capture(), id, version, key, input);
    }

    @PostMapping("/{id}/items/{itemId}/{action:deliver|verify|cancel|recovery|recover}")
    TransferViews.Detail physical(
            @PathVariable long id,
            @PathVariable long itemId,
            @PathVariable String action,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody Physical input) {
        return service.physical(actors.capture(), id, itemId, version, key, action, input);
    }

    @GetMapping("/receipts/pending")
    TransferViews.Page<TransferViews.PendingReceipt> pending(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int pageSize,
            @RequestParam(required = false) @Min(1) Long itemId) {
        return service.pending(actors.capture(), page, pageSize, itemId);
    }

    @PostMapping("/receipts/{itemId}/grant")
    TransferViews.Grant grant(@PathVariable long itemId) {
        return service.grant(actors.capture(), itemId);
    }

    @PostMapping("/receipts/{itemId}/{action:receive|refuse}")
    TransferViews.Item receive(
            @PathVariable long itemId,
            @PathVariable String action,
            @RequestHeader("If-Match-Version") @Min(0) long version,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody Receipt input) {
        return service.receipt(actors.capture(), itemId, version, key, action, input);
    }
}
