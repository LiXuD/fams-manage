package com.fams.repair;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.repair.RepairReadRows.Header;

import java.time.LocalDateTime;
import java.util.Set;

import org.junit.jupiter.api.Test;

class RepairDetailPolicyTest {
    @Test
    void openFactoryFollowupFreezesPhysicalActionsButKeepsReassignment() {
        var actor = new Current(1L, "owner", 2L, 3L, Set.of(Role.WAREHOUSE_OPERATOR, Role.ASSET_ADMIN));
        var row = mock(Header.class);
        when(row.repairStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(row.processorAccountId()).thenReturn(1L);
        when(row.acceptedAt()).thenReturn(LocalDateTime.of(2026, 12, 19, 9, 0));
        var policy = new RepairDetailPolicy(actor, row, 2L, null);
        var handling = new RepairDetailPolicy.Handling(false, true, true);
        var returns = new RepairDetailPolicy.ReturnAccess(false, true);
        var available = policy.actions(handling, returns, false, null);
        assertTrue(available.requestScrap());
        assertTrue(available.requestLoss());
        assertTrue(available.deliverReturn());
        assertTrue(available.changeReturnTarget());
        var frozen = policy.actions(handling, returns, false, new RepairViews.FactorySummary(null, null, 1L, true));
        assertFalse(frozen.requestLoss());
        assertFalse(frozen.requestScrap());
        assertFalse(frozen.deliverReturn());
        assertFalse(frozen.changeReturnTarget());
        assertTrue(frozen.reassign());
        assertTrue(frozen.manageFactory());
    }

    @Test
    void unrelatedWarehouseOperatorHasNoFactoryFlagOrOwnershipRights() {
        var actor = new Current(1L, "other", 2L, 3L, Set.of(Role.WAREHOUSE_OPERATOR));
        var row = mock(Header.class);
        when(row.repairStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(row.processorAccountId()).thenReturn(4L);
        var policy = new RepairDetailPolicy(actor, row, 2L, null);
        var actions = policy.actions(new RepairDetailPolicy.Handling(false, false, true),
                new RepairDetailPolicy.ReturnAccess(false, true), false, null);
        assertNull(actions.manageFactory());
        assertFalse(actions.acceptInPlace());
        assertFalse(actions.acceptAway());
    }
}
