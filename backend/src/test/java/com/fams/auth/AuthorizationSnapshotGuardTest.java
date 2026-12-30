package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

class AuthorizationSnapshotGuardTest {
    private final AuthAccountMapper accounts = mock(AuthAccountMapper.class);
    private final AccountAdminMapper admin = mock(AccountAdminMapper.class);
    private final MyBatisAuthAccountStore store = new MyBatisAuthAccountStore(accounts, admin);

    @ParameterizedTest
    @CsvSource({"1,1,true", "0,1,false", "1,0,false", "0,0,false"})
    void grantRequiresAllReferencedVersionsToBeCurrent(int organization, int warehouse, boolean granted) {
        var account = mock(AuthAccountRow.class);
        when(account.id()).thenReturn(7L);
        when(accounts.findById(7)).thenReturn(account);
        when(accounts.findRoles(7)).thenReturn(List.of(Role.EMPLOYEE));
        var assignment = mock(AuthorizationAdminRow.class);
        when(assignment.id()).thenReturn(8L);
        when(assignment.role()).thenReturn(Role.WAREHOUSE_OPERATOR);
        var system = mock(AuthorizationAdminRow.class);
        when(system.id()).thenReturn(9L);
        when(system.role()).thenReturn(Role.SYSTEM_ADMIN);
        when(admin.findActiveAuthorizations(7)).thenReturn(List.of(assignment, system));
        var scope = DataScope.SPECIFIED_WAREHOUSES;
        when(admin.findScopes(8)).thenReturn(List.of(new AuthorizationScopeRow(10, scope)));
        when(admin.findOrganizationReferences(10)).thenReturn(List.of(new VersionedReferenceRow(1, 2)));
        when(admin.findWarehouseReferences(10)).thenReturn(List.of(new VersionedReferenceRow(3, 4)));
        when(admin.countCurrentOrganization(1, 2)).thenReturn(organization);
        when(admin.countCurrentWarehouse(3, 4)).thenReturn(warehouse);
        var snapshot = store.loadPermissions(7);
        assertThat(snapshot.dataScopes().contains(scope)).isEqualTo(granted);
        assertThat(snapshot.scopeGrants()).hasSize(granted ? 1 : 0);
        verify(admin, never()).findScopes(9);
        verify(admin, never()).findFieldPermissions(9);
    }

    @Test
    void lostStateUpdateCannotReturnAnUnrelatedSnapshot() {
        assertThatThrownBy(() -> store.clearFailedLogins(7, Instant.EPOCH))
                .isInstanceOf(IllegalStateException.class).hasMessage("Authentication state changed concurrently.");
        verify(accounts, never()).findById(7);
    }

    @Test
    void costFieldRequiresCurrentAdminRoleBeforeCheckingFieldGrant() {
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var permissions = mock(AuthAccountStore.class);
        when(actors.capture()).thenReturn(actor);
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "employee", 8, 9, Set.of(Role.EMPLOYEE)));
        var costs = new RepairCostAccess(actors, permissions);
        assertThatThrownBy(costs::mayReadReportCosts).isInstanceOf(AuthOperationException.class);
        verifyNoInteractions(permissions);
    }

    @Test
    void inventoryBindingCannotBeReusedByAnotherAccount() {
        var sessions = mock(MiniSessionService.class);
        var current = mock(MiniSessionService.Current.class);
        var account = mock(AuthAccount.class);
        when(account.id()).thenReturn(8L);
        when(current.account()).thenReturn(account);
        when(sessions.requireCurrent("session")).thenReturn(current);
        var actor = mock(RequisitionActorContext.Actor.class);
        when(actor.id()).thenReturn(7L);
        when(actor.miniToken()).thenReturn("session");
        var port = new InventoryIdentityPort(sessions);
        assertThatThrownBy(() -> port.bindingId(actor)).isInstanceOf(AuthOperationException.class);
        verify(current, never()).bindingId();
    }

    @Test
    void eligibilityUsesLockedQueryResult() {
        var db = mock(JdbcTemplate.class);
        var port = new InventoryExecutorPort(db);
        when(db.queryForList(anyString(), eq(Long.class), eq(7L))).thenReturn(List.of(7L));
        assertThat(port.eligible(7)).isTrue();
        assertThat(port.eligible(8)).isFalse();
    }
}
