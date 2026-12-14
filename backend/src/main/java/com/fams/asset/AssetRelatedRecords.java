package com.fams.asset;

import com.fams.auth.AssetActorContext;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Asset-scoped summaries. Original documents are opened through their own authorization gates. */
@Profile("fams-product")
@Service
class AssetRelatedRecords {
    enum Section { CUSTODY, INVENTORY, REPAIR, LOSS, SCRAP }

    record Item(String kind, String id, String status, OffsetDateTime occurredAt) {}

    record Page(int page, int pageSize, long total, List<Item> items) {}

    private final AssetService assets;
    private final RequisitionActorContext actors;
    private final AssetRelatedRecordsMapper mapper;

    AssetRelatedRecords(AssetService assets, RequisitionActorContext actors, AssetRelatedRecordsMapper mapper) {
        this.assets = assets;
        this.actors = actors;
        this.mapper = mapper;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Page list(AssetActorContext.Actor actor, RequisitionActorContext.Actor identity,
            long assetId, Section section, int page, int size) {
        var current = actors.revalidateLocked(identity);
        assets.get(actor, assetId);
        var scope = new AssetRelatedRecordsMapper.Scope(assetId, section, current.has(Role.ASSET_ADMIN),
                current.id(), current.employeeId(), current.organizationId(),
                current.has(Role.DEPARTMENT_ASSET_MANAGER), current.has(Role.EMPLOYEE));
        long total = mapper.count(scope);
        var items = mapper.list(scope, size, (page - 1L) * size).stream()
                .map(row -> new Item(row.kind(), Long.toString(row.id()), row.status(),
                        row.occurredAt().atOffset(ZoneOffset.UTC)))
                .toList();
        return new Page(page, size, total, items);
    }
}
