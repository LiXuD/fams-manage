package com.fams.report;

import com.fams.auth.AssetActorContext;
import java.util.function.Function;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("fams-product")
@RequestMapping("/api/v1/operations-reports")
class ReportSummaryCsvController {
    private final AssetActorContext actors;
    private final ReportSummaryCsvService reports;

    ReportSummaryCsvController(AssetActorContext actors, ReportSummaryCsvService reports) {
        this.actors = actors;
        this.reports = reports;
    }

    @GetMapping("/inventory-progress.csv")
    ResponseEntity<String> inventoryProgress() {
        return download("inventory-progress.csv", reports::inventoryProgress);
    }

    @GetMapping("/asset-distribution.csv")
    ResponseEntity<String> assetDistribution() {
        return download("asset-distribution.csv", reports::assetDistribution);
    }

    @GetMapping("/movement-trend.csv")
    ResponseEntity<String> movementTrend() {
        return download("movement-trend.csv", reports::movementTrend);
    }

    private ResponseEntity<String> download(String filename, Function<AssetActorContext.Actor, String> export) {
        var actor = actors.requireAssetAdmin();
        return ReportCsvExport.csv(filename, () -> export.apply(actor),
                ReportSummaryCsvService.ExportLimit.class::isInstance);
    }
}
