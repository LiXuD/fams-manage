package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthSessionBoundaryTest {
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final AuthAccountStore accounts = mock(AuthAccountStore.class);
    private final MiniSessionService mini = mock(MiniSessionService.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);

    @Test
    void absentAndMalformedSessionsCannotCarryCsrfOrBusinessIdentity() {
        var sessions = new AuthSessionManager(clock, () -> "test");
        invalid(() -> sessions.requireCsrf(request, "test"));
        assertThat(request.getSession(false)).isNull();
        request.getSession().setAttribute(AuthSessionManager.SESSION_ATTRIBUTE, "stale");
        invalid(() -> sessions.requireCsrf(request, "test"));
        invalid(() -> sessions.requireCurrent(request, id -> accounts.findById(id).orElseThrow()));
        assertThat(request.getSession(false)).isNull();
        invalid(() -> AuthRequestContext.account(request));
        invalid(() -> AuthRequestContext.session(request));
        verifyNoInteractions(accounts);
    }

    @Test
    void revokedRolesAndExpiredSessionsCannotReuseCapturedAuthority() {
        var identity = new RequisitionActorContext(request, accounts, mini, db, clock);
        var actor = new RequisitionActorContext.Actor(1, 2, 3, Instant.MAX, "mini", UUID.randomUUID());
        invalid(() -> identity.revalidateLocked(actor));
        when(db.queryForList(contains("FOR UPDATE"), eq(Long.class), eq(1L))).thenReturn(List.of(1L));
        when(accounts.findById(1)).thenReturn(Optional.of(account(1, true)));
        invalid(() -> identity.revalidateLocked(actor));
        var enabled = account(1, false);
        when(accounts.findById(1)).thenReturn(Optional.of(enabled));
        when(mini.requireCurrent("mini")).thenReturn(
                new MiniSessionService.Current(account(2, false), "5", 1, Instant.MAX, Instant.MAX));
        invalid(() -> identity.revalidateLocked(actor));
        assertThat(AuthSessionValidator.isCurrent(enabled, 2, 4, Instant.MAX, Instant.EPOCH)).isFalse();
        assertThat(AuthSessionValidator.isCurrent(enabled, 2, 3, null, Instant.EPOCH)).isFalse();
        assertThat(AuthSessionValidator.isCurrent(enabled, 2, 3, Instant.EPOCH, Instant.EPOCH)).isFalse();
    }

    @Test
    void exportChecksBothRevalidatedActorAndExplicitFieldGrant() {
        var identities = mock(RequisitionActorContext.class);
        var access = new AssetLedgerExportAccess(identities, accounts);
        var actor = new RequisitionActorContext.Actor(1, 2, 3, Instant.MAX, null, UUID.randomUUID());
        var report = new AssetActorContext.Actor(1, "admin", false, false, "ASSET_ADMIN", "id");
        when(identities.capture()).thenReturn(actor);
        when(identities.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "reader", 2, 3, Set.of(Role.EMPLOYEE)));
        forbidden(() -> access.require(actor));
        forbidden(() -> access.requireReportExport(report));
        when(identities.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(4, "other", 2, 3, Set.of(Role.ASSET_ADMIN)));
        forbidden(() -> access.requireReportExport(report));
        verifyNoInteractions(accounts);
        when(identities.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "admin", 2, 3, Set.of(Role.ASSET_ADMIN)));
        when(accounts.loadPermissions(1)).thenReturn(AuthPolicy.snapshot("1", List.of(), 3, 2));
        forbidden(() -> access.requireReportExport(report));
        when(accounts.loadPermissions(1)).thenReturn(
                new PermissionSnapshot("1", List.of(), List.of(), List.of("BULK_EXPORT"), 3, List.of()));
        assertThatCode(() -> access.requireReportExport(report)).doesNotThrowAnyException();
    }

    @Test
    void missingNameDoesNotCreateAnIdentityAndInitialPolicyChecksOptionalName() {
        assertThat(AccountNames.normalizeUsername(null)).isEmpty();
        assertThrows(AuthValidationException.class, () -> PasswordPolicy.validateInitialPassword(null));
        assertThrows(AuthValidationException.class, () -> PasswordPolicy.validateInitialPassword("short"));
        assertThatCode(() -> PasswordPolicy.validateInitialPassword("example-data", " ")).doesNotThrowAnyException();
    }

    private AuthAccount account(long id, boolean reset) {
        return new AuthAccount(id, "name", "", AccountStatus.ENABLED, reset, 0, null, 2, 3, Set.of(Role.EMPLOYEE));
    }

    private void invalid(Runnable operation) {
        assertThat(assertThrows(AuthOperationException.class, operation::run).code()).isEqualTo("AUTH_SESSION_INVALID");
    }

    private void forbidden(Runnable operation) {
        assertThat(assertThrows(AuthOperationException.class, operation::run).code()).isEqualTo("AUTH_FORBIDDEN");
    }
}
