package com.fams.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Checks repair cost visibility in the same transaction as the protected data. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class RepairCostAccess {
    private final RequisitionActorContext identities;
    private final AuthAccountStore accounts;

    public RepairCostAccess(RequisitionActorContext identities, AuthAccountStore accounts) {
        this.identities = identities;
        this.accounts = accounts;
    }

    public boolean mayReadReportCosts() {
        var current = identities.revalidateLocked(identities.capture());
        if (!current.has(Role.ASSET_ADMIN)) {
            throw AuthOperationException.forbidden();
        }
        return mayRead(current);
    }

    /** Called after the repair owner locks and revalidates the current business identity. */
    public boolean mayRead(RequisitionActorContext.Current current) {
        return accounts.loadPermissions(current.id()).fieldPermissions().contains("REPAIR_COST");
    }
}
