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
                .map(row -> new Entry(Long.toString(row.id()), row.eventType(), row.occurredAt().toInstant(ZoneOffset.UTC),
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
    record Entry(String id, String eventType, Instant occurredAt, String businessType, String businessId,
                 String summary) {}
    record Result(Card asset, int page, boolean more, List<Entry> timeline) {}
}
