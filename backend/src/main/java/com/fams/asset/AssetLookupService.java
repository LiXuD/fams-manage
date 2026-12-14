package com.fams.asset;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.product.contract.model.AssetCardStage;
import com.fams.product.contract.model.AssetException;
import com.fams.product.contract.model.AssetLifecycle;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Profile("fams-product")
class AssetLookupService {
    private static final int PAGE_SIZE = 30;
    // Display names are independent of the restricted event summary and business identifiers.
    private static final Map<String, String> EVENT_LABELS = Map.ofEntries(
            Map.entry("ASSET_DRAFT_CREATED", "创建资产草稿"),
            Map.entry("ASSET_DRAFT_CANCELLED", "取消资产草稿"),
            Map.entry("ASSET_DRAFT_COPIED", "复制资产草稿"),
            Map.entry("ASSET_UPDATED", "更新资产卡片"),
            Map.entry("ASSET_TAG_BATCH_PRINT_REQUESTED", "批量打印标签"),
            Map.entry("ASSET_TAG_PLACEMENT_CONFIRMED", "确认贴标"),
            Map.entry("ASSET_TAG_REPLACED", "更换资产标签"),
            Map.entry("ASSET_TAG_REPRINT_REQUESTED", "补打标签"),
            Map.entry("ASSET_INITIAL_IMPORTED", "期初承接"),
            Map.entry("ASSET_INITIAL_ROLLED_BACK", "撤销期初承接"),
            Map.entry("ASSET_DAILY_IMPORTED", "日常导入"),
            Map.entry("ASSET_DAILY_IMPORT_ROLLED_BACK", "撤销日常导入"),
            Map.entry("REQUISITION_RECEIVED", "领用接收"),
            Map.entry("BORROW_RECEIVED", "借用接收"),
            Map.entry("RETURN_ACCEPTED", "归还验收"),
            Map.entry("RETURN_DAMAGE_REPAIR", "归还转维修"),
            Map.entry("RETURN_MISSING_APPROVAL_REQUIRED", "归还缺失待审批"),
            Map.entry("RETURN_MISSING_REPORTED", "归还缺失转报失"),
            Map.entry("TRANSFER_COMPLETED", "完成调拨"),
            Map.entry("ASSET_TRANSFERRED", "资产调拨"),
            Map.entry("REPAIR_FACTORY_DISPATCHED", "返厂发出"),
            Map.entry("REPAIR_FACTORY_ORIGINAL_RECEIVED", "返厂原机收回"),
            Map.entry("REPAIR_FACTORY_PARTS_OBSERVED", "返厂配件核对"),
            Map.entry("FACTORY_REPLACEMENT_ORIGIN", "返厂换机来源登记"),
            Map.entry("REPAIR_ACCEPTED", "受理原地维修"),
            Map.entry("REPAIR_ACCEPTED_AWAY", "维修受理，实物已移交"),
            Map.entry("REPAIR_COMPLETED_INBOUND", "维修完成入库"),
            Map.entry("REPAIR_PROXY_RETURN_RECEIVED", "维修返还代确认"),
            Map.entry("REPAIR_RESTORED_IN_PLACE", "原地修复"),
            Map.entry("REPAIR_RETURN_RECEIVED", "维修返还接收"),
            Map.entry("LOSS_CONFIRMED", "确认遗失"),
            Map.entry("LOSS_RECOVERED", "遗失找回"),
            Map.entry("LOSS_SEARCH_STARTED", "开始查找"),
            Map.entry("SCRAP_REQUESTED", "申请报废"),
            Map.entry("SCRAP_SOURCE_RESTORED", "恢复报废前状态"),
            Map.entry("SCRAP_EXECUTED", "完成报废"),
            Map.entry("SCRAP_CORRECTED_RESTORED", "报废纠正后恢复"),
            Map.entry("SCRAP_REVERSED_RESTORED", "报废冲正后恢复"),
            Map.entry("SCRAP_RECOVERED_REREGISTERED", "报废后找回并重新纳管"));
    private final RequisitionActorContext actors;
    private final AssetRepository assetRepository;
    private final AssetSecretCodec codec;
    private final AssetRepairPort repairs;
    private final AssetLossPort losses;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    AssetLookupService(RequisitionActorContext actors, AssetRepository assetRepository, JdbcTemplate db,
            ObjectMapper json, AssetSecretCodec codec, AssetRepairPort repairs, AssetLossPort losses) {
        this.actors = actors;
        this.assetRepository = assetRepository;
        this.db = db;
        this.json = json;
        this.codec = codec;
        this.repairs = repairs;
        this.losses = losses;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Result lookup(RequisitionActorContext.Actor actor, String assetCode, int page) {
        var current = actors.revalidateLocked(actor);
        boolean global = current.globalApplicant();
        var asset = findVisible(current, assetCode, null, false);
        var id = Long.parseLong(asset.id());
        var rows = assetRepository.timeline(id, PAGE_SIZE + 1, (page - 1) * PAGE_SIZE).stream()
                .map(row -> new Entry(Long.toString(row.id()), row.eventType(),
                        EVENT_LABELS.getOrDefault(row.eventType(), "其他资产事件"), row.occurredAt().toInstant(ZoneOffset.UTC),
                        global ? row.businessType() : null,
                        global ? Long.toString(row.businessId()) : null,
                        global ? json.readTree(row.summaryJson()).path("summary").asText() : null))
                .toList();
        boolean more = rows.size() > PAGE_SIZE;
        return new Result(asset, page, more, more ? List.copyOf(rows.subList(0, PAGE_SIZE)) : rows);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public ScanResult scan(RequisitionActorContext.Actor actor, String token) {
        var current = actors.revalidateLocked(actor);
        if (!(current.globalApplicant() || current.has(Role.EMPLOYEE) || current.has(Role.DEPARTMENT_ASSET_MANAGER))
                || !token.matches("[A-Za-z0-9_-]{43}")) {
            throw AssetOperationException.notFound();
        }
        Long id = assetRepository.assetIdByTokenHash(codec.hash(token));
        if (id == null) {
            throw AssetOperationException.notFound();
        }
        var actions = new ArrayList<>(assetRepository.scanActions(id, current.id(), current.employeeId(),
                current.has(Role.ASSET_ADMIN)));
        Card asset = findVisible(current, null, id, !actions.isEmpty());
        if (!"SCRAPPED".equals(asset.lifecycle())) {
            if (!repairs.eligible(current, id, 1, 1).items().isEmpty()) {
                actions.add(new AssetScanAction("REPAIR", Long.toString(id), null, null));
            }
            if (!losses.eligibleAsset(current, id, 1, 1).items().isEmpty()) {
                actions.add(new AssetScanAction("LOSS", Long.toString(id), null, null));
            }
        } else {
            actions.clear();
        }
        return new ScanResult(asset.assetCode(), asset.name(), AssetLifecycle.fromValue(asset.lifecycle()),
                AssetException.fromValue(asset.exception()), AssetCardStage.ACTIVE, List.copyOf(actions));
    }

    private Card findVisible(RequisitionActorContext.Current current, String assetCode, Long assetId,
            boolean contextual) {
        var matching = db.query("""
                SELECT a.id,a.asset_code,a.name,a.lifecycle_status,a.exception_status
                FROM fams_asset a
                WHERE (a.asset_code=? OR a.id=?) AND a.card_stage='ACTIVE' AND a.lifecycle_status<>'WAITING_INBOUND'
                    AND (? OR ? OR a.responsible_employee_id=? OR a.department_responsible_employee_id=?
                        OR (a.using_organization_id=? AND (a.custody_type='SHARED' OR ?))
                        OR EXISTS (SELECT 1 FROM fams_loan l WHERE l.open_asset_id=a.id
                            AND l.borrower_employee_id=?))
                """, (row, index) -> new Card(row.getString("id"), row.getString("asset_code"), row.getString("name"),
                row.getString("lifecycle_status"), row.getString("exception_status")),
                assetCode, assetId, contextual, current.globalApplicant(), current.employeeId(), current.employeeId(), current.organizationId(),
                current.has(Role.DEPARTMENT_ASSET_MANAGER), current.employeeId());
        if (matching.isEmpty()) {
            throw AssetOperationException.notFound();
        }
        return matching.getFirst();
    }

    record ScanResult(String assetCode, String assetName, AssetLifecycle lifecycle, AssetException exception,
                      AssetCardStage cardStage, List<AssetScanAction> actions) {}

    record Card(String id, String assetCode, String name, String lifecycle, String exception) {}
    record Entry(String id, String eventType, String eventLabel, Instant occurredAt, String businessType, String businessId,
                 String summary) {}
    record Result(Card asset, int page, boolean more, List<Entry> timeline) {}
}
