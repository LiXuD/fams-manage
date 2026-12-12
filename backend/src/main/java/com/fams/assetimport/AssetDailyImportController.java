package com.fams.assetimport;

import com.fams.auth.AssetActorContext;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Profile("fams-product")
@RestController
@Validated
@RequestMapping("/api/v1/asset-import-batches")
class AssetDailyImportController {
    private final AssetDailyImportService imports;
    private final AssetActorContext actors;

    AssetDailyImportController(AssetDailyImportService imports, AssetActorContext actors) {
        this.imports = imports;
        this.actors = actors;
    }

    @PostMapping("/{batchId}/confirm-daily")
    AssetDailyImportService.Confirmation confirm(@PathVariable UUID batchId,
            @RequestHeader("If-Match-Version") @Min(1) long version) {
        return imports.confirm(actors.requireWarehouseOperator().id(), batchId, version);
    }
}
