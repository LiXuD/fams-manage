package com.fams.report;

import com.fams.assetimport.AssetImportWorkbook;
import com.fams.auth.AssetActorContext;
import com.fams.auth.AssetLedgerExportAccess;
import com.fams.auth.RequisitionActorContext;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("fams-product")
class ReportSummaryCsvService {
    private static final int EXPORT_LIMIT = 10_000;
    private final SealedInventoryReportService inventory;
    private final AssetCustodyReportService assets;
    private final AssetMovementReportService movements;
    private final AssetLedgerExportAccess exports;
    private final RequisitionActorContext identities;
    private final JdbcTemplate db;

    ReportSummaryCsvService(SealedInventoryReportService inventory, AssetCustodyReportService assets,
            AssetMovementReportService movements, AssetLedgerExportAccess exports,
            RequisitionActorContext identities, JdbcTemplate db) {
        this.inventory = inventory;
        this.assets = assets;
        this.movements = movements;
        this.exports = exports;
        this.identities = identities;
        this.db = db;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public String inventoryProgress(AssetActorContext.Actor actor) {
        exports.require(identities.capture());
        var page = inventory.progress(null, EXPORT_LIMIT);
        if (page.nextBefore() != null) {
            throw new ExportLimit();
        }
        var rows = page.items().stream().map(row -> String.join(",", row.taskId(), csv(row.name()),
                row.status(), row.dueAt().toString(), Long.toString(row.expected()), Long.toString(row.accepted()))).toList();
        return export(actor, "INVENTORY_PROGRESS_REPORT", "taskId,name,status,dueAt,expected,accepted", rows);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public String assetDistribution(AssetActorContext.Actor actor) {
        exports.require(identities.capture());
        var distribution = assets.distribution();
        List<String> rows = new ArrayList<>();
        distribution.organizations().forEach(row -> rows.add(group("ORGANIZATION", row.id(), row.name(), row.count())));
        distribution.categories().forEach(row -> rows.add(group("CATEGORY", row.id(), row.name(), row.count())));
        distribution.custody().forEach(row -> rows.add(group("CUSTODY", row.custodyType(), null, row.count())));
        var quality = distribution.custodyQuality();
        rows.add(group("CUSTODY_QUALITY", "COMPLETE", null, quality.complete()));
        rows.add(group("CUSTODY_QUALITY", "EFFECTIVE", null, quality.effective()));
        rows.add(group("CUSTODY_QUALITY", "EXCLUDED", null, quality.excluded()));
        return export(actor, "ASSET_DISTRIBUTION_REPORT", "dimension,key,name,count", rows);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public String movementTrend(AssetActorContext.Actor actor) {
        exports.require(identities.capture());
        var rows = movements.trend().stream().flatMap(month -> month.counts().stream().map(row -> String.join(",",
                month.from().toString(), month.toExclusive().toString(), row.kind().name(), Long.toString(row.count())))).toList();
        return export(actor, "ASSET_MOVEMENT_TREND_REPORT", "from,toExclusive,kind,count", rows);
    }

    private String export(AssetActorContext.Actor actor, String resource, String columns, List<String> rows) {
        if (rows.size() > EXPORT_LIMIT) {
            throw new ExportLimit();
        }
        db.update("""
                INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,
                    resource_id,occurred_at,detail_json)
                VALUES (?,?,?,'OPERATIONS_REPORT_EXPORTED',?,0,UTC_TIMESTAMP(3),JSON_OBJECT('rows',?))
                """, actor.requestId(), actor.id(), actor.role(), resource, rows.size());
        return "\uFEFF" + columns + "\r\n" + String.join("\r\n", rows);
    }

    private static String group(String dimension, String key, String name, long count) {
        return String.join(",", dimension, csv(key), csv(name), Long.toString(count));
    }

    private static String csv(String value) {
        return "\"" + AssetImportWorkbook.safeExportCell(value).replace("\"", "\"\"") + "\"";
    }

    static final class ExportLimit extends RuntimeException {}
}
