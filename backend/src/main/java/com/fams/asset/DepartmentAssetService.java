package com.fams.asset;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("fams-product")
class DepartmentAssetService {
    enum Scope {
        SHARED, DEPARTMENT, PERSONAL
    }

    private static final int PAGE_SIZE = 20;
    private final RequisitionActorContext actors;
    private final DepartmentAssetRepository assets;

    DepartmentAssetService(RequisitionActorContext actors, DepartmentAssetRepository assets) {
        this.actors = actors;
        this.assets = assets;
    }

    @Transactional
    public Page list(RequisitionActorContext.Actor actor, Scope scope, int page) {
        var current = actors.revalidateLocked(actor);
        boolean departmentManager = current.has(Role.DEPARTMENT_ASSET_MANAGER);
        if (scope != Scope.SHARED && !departmentManager) {
            throw new AssetOperationException("DEPARTMENT_ASSET_SCOPE_FORBIDDEN",
                    "The department asset manager role is required.", 403);
        }
        var rows = assets.list(current.organizationId(), scope == Scope.DEPARTMENT ? null : scope.name(), PAGE_SIZE + 1,
                (page - 1) * PAGE_SIZE);
        boolean more = rows.size() > PAGE_SIZE;
        var items = rows.stream().limit(PAGE_SIZE).map(row -> new Asset(row.id(), row.assetCode(),
                row.name(), row.model(), row.custodyType(), row.lifecycle(), row.exception(),
                row.locationName(), row.responsibleName())).toList();
        return new Page(items, page, more, departmentManager);
    }

    record Asset(String id, String assetCode, String name, String model, String custodyType,
                 String lifecycle, String exception, String locationName, String responsibleName) {}
    record Page(List<Asset> items, int page, boolean more, boolean departmentManager) {}
}
