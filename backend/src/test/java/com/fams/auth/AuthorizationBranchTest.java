package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.DataScopeGrant;
import com.fams.product.contract.model.DataScopeType;
import com.fams.product.contract.model.OrganizationReference;
import com.fams.product.contract.model.SensitiveFieldPermission;
import jakarta.servlet.FilterChain;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AuthorizationBranchTest {
    private final AccountAdminRepository repository = mock(AccountAdminRepository.class);
    private final AccountAdminService admin = new AccountAdminService(repository, null, null,
            null, new ObjectMapper(), Clock.systemUTC(), null);

    @Test
    void systemAdminRequiresBothScopesAndFieldPermissionsToBeEmpty() {
        var scope = new DataScopeGrant();
        var permission = SensitiveFieldPermission.values()[0];
        assertThatCode(() -> validate(Role.SYSTEM_ADMIN, List.of(), Set.of())).doesNotThrowAnyException();
        var scoped = assertThrows(AuthOperationException.class,
                () -> validate(Role.SYSTEM_ADMIN, List.of(scope), Set.of()));
        var granted = assertThrows(AuthOperationException.class,
                () -> validate(Role.SYSTEM_ADMIN, List.of(), Set.of(permission)));
        assertThat(scoped.code()).isEqualTo("AUTH_RELATION_CONFLICT");
        assertThat(granted.code()).isEqualTo("AUTH_RELATION_CONFLICT");
        verifyNoInteractions(repository);
    }

    @Test
    void rejectStaleOrganizationVersion() {
        var reference = new OrganizationReference().id("5").version(3L);
        var scope = new DataScopeGrant().scopeType(DataScopeType.SPECIFIED_ORGANIZATIONS)
                .organizations(Set.of(reference)).warehouses(Set.of());
        var error = assertThrows(AuthOperationException.class,
                () -> validate(Role.EMPLOYEE, List.of(scope), Set.of()));
        assertThat(error.code()).isEqualTo("AUTH_VERSION_CONFLICT");
        verify(repository).countCurrentOrganization(5L, 3L);
    }

    private void validate(Role role, List<DataScopeGrant> scopes, Set<SensitiveFieldPermission> permissions) {
        ReflectionTestUtils.invokeMethod(admin, "validateAuthorization", role, scopes, permissions);
    }

    @Test
    void protectedRequestMapsDenialAndOtherFailuresToDistinctAuditEvents() throws Exception {
        checkAudit(AuthOperationException.forbidden(), SecurityEventType.AUTHORIZATION_REJECTED);
        checkAudit(AuthOperationException.versionConflict(), SecurityEventType.OPERATION_REJECTED);
    }

    private void checkAudit(AuthOperationException failure, SecurityEventType event) throws Exception {
        var auth = mock(AuthApplicationService.class);
        var sessions = mock(AuthSessionManager.class);
        var filter = new AuthRequestFilter(auth, sessions, new ObjectMapper(), null);
        var request = new MockHttpServletRequest("GET", "/api/v1/assets");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        when(sessions.requireCurrent(eq(request), any())).thenThrow(failure);
        filter.doFilterInternal(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(failure.status());
        assertThat(response.getContentAsString()).contains(failure.code());
        verify(auth).audit(isNull(), eq(event), eq(AuthRequestContext.requestId(request)), eq(failure.code()));
        verifyNoInteractions(chain);
    }

    @ParameterizedTest
    @CsvSource({"GET,false", "HEAD,false", "OPTIONS,false", "POST,true", "PATCH,true", "DELETE,true"})
    void csrfRequirementFollowsMethod(String method, boolean write) throws Exception {
        var auth = mock(AuthApplicationService.class);
        var sessions = mock(AuthSessionManager.class);
        var filter = new AuthRequestFilter(auth, sessions, new ObjectMapper(), null);
        var request = new MockHttpServletRequest(method, "/api/v1/assets");
        request.addHeader("X-CSRF-Token", "fixture");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        var session = mock(AuthSession.class);
        when(session.accountId()).thenReturn(2L);
        when(sessions.requireCurrent(eq(request), any())).thenReturn(session);
        when(auth.requireCurrentAccount(2)).thenReturn(mock(AuthAccount.class));
        filter.doFilterInternal(request, response, chain);
        verify(sessions, org.mockito.Mockito.times(write ? 1 : 0)).requireCsrf(request, "fixture");
        verify(chain).doFilter(request, response);
    }

    @ParameterizedTest
    @CsvSource({",true", "1,true", "0,false", "-1,false"})
    void indefiniteAndFutureLocksStopAuthenticationBeforePasswordCheck(Long seconds, boolean blocked) {
        var store = mock(AuthAccountStore.class);
        var passwords = mock(PasswordEncoder.class);
        var auth = new AuthApplicationService(store, passwords, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), null);
        var locked = new AuthAccount(1, "user", "hash", AccountStatus.LOCKED, false, 5,
                seconds == null ? null : Instant.EPOCH.plusSeconds(seconds), 1, 1, Set.of(Role.EMPLOYEE));
        when(store.findByNormalizedUsername(any())).thenReturn(Optional.of(locked));
        if (blocked) {
            var failure = assertThrows(AuthOperationException.class,
                    () -> auth.authenticate("user", "fixture", UUID.randomUUID()));
            assertThat(failure.code()).isEqualTo("AUTHENTICATION_FAILED");
            verifyNoInteractions(passwords);
        } else {
            var enabled = mock(AuthAccount.class);
            when(passwords.matches("fixture", "hash")).thenReturn(true);
            when(store.clearFailedLogins(1, Instant.EPOCH)).thenReturn(enabled);
            assertThat(auth.authenticate("user", "fixture", UUID.randomUUID())).isSameAs(enabled);
        }
    }

    @Test
    void selfScopeCannotCarryAnExplicitWarehouse() {
        var scope = new DataScopeGrant().scopeType(DataScopeType.SELF)
                .addWarehousesItem(new com.fams.product.contract.model.CatalogReference().id("4").version(1L));
        var error = assertThrows(AuthOperationException.class,
                () -> ReflectionTestUtils.invokeMethod(AccountAdminService.class, "validateScopeReferences", scope));
        assertThat(error.code()).isEqualTo("AUTH_RELATION_CONFLICT");
    }

    @ParameterizedTest
    @CsvSource({"false,DISABLED,AUTH_SESSION_INVALID", "true,ENABLED,AUTH_IDEMPOTENCY_CONFLICT"})
    void initialChangeRequiresEnabledAccountAndReplayEpoch(boolean replay, AccountStatus status, String code) {
        var store = mock(AuthAccountStore.class);
        var passwords = mock(PasswordEncoder.class);
        var payload = mock(AuthPayloadFingerprint.class);
        var auth = new AuthApplicationService(store, passwords, Clock.systemUTC(), payload);
        var account = new AuthAccount(1, "user", "hash", status, true, 0, null, 3, 1, Set.of(Role.EMPLOYEE));
        when(store.findById(1)).thenReturn(Optional.of(account));
        when(payload.initialPasswordChange("old", "new")).thenReturn("same");
        if (replay) {
            var recorded = new AuthIdempotencyRecord(1, "changeInitialPassword", "key", "same", 2,
                    Instant.EPOCH, Instant.EPOCH.plusSeconds(86400));
            when(store.findIdempotency(1, "changeInitialPassword", "key")).thenReturn(Optional.of(recorded));
        }
        var error = assertThrows(AuthOperationException.class,
                () -> auth.changeInitialPassword(1, "old", "new", "key", UUID.randomUUID()));
        assertThat(error.code()).isEqualTo(code);
        verifyNoInteractions(passwords);
    }

    @Test
    void assetAuditAndInboundRolesAreIndependent() {
        var request = new MockHttpServletRequest();
        var account = mock(AuthAccount.class);
        request.setAttribute(AuthRequestContext.ACCOUNT_ATTRIBUTE, account);
        when(account.roles()).thenReturn(Set.of(Role.AUDIT_READ_ONLY), Set.of(Role.AUDIT_READ_ONLY));
        assertThrows(AuthOperationException.class, () -> new AssetActorContext(request).requireRead());
        assertThrows(AuthOperationException.class, () -> new InboundActorContext(request).requireReader());
        when(account.roles()).thenReturn(Set.of(Role.ASSET_ADMIN));
        assertThat(new InboundActorContext(request).requireReader().role()).isEqualTo("ASSET_ADMIN");
    }

    @Test
    void attachmentReadAndWriteRevalidateDifferentRoles() {
        var actors = mock(RequisitionActorContext.class);
        var source = mock(RequisitionActorContext.Actor.class);
        when(actors.capture()).thenReturn(source);
        when(actors.revalidateLocked(any())).thenReturn(
                new RequisitionActorContext.Current(1, "user", 2, 3, Set.of(Role.EMPLOYEE)),
                new RequisitionActorContext.Current(1, "admin", 2, 3, Set.of(Role.ASSET_ADMIN)));
        var reader = new AttachmentReaderContext(actors);
        assertThrows(AuthOperationException.class, reader::requireReaderLocked);
        assertThat(reader.requireReaderLocked().id()).isOne();
        var user = new AttachmentActorContext.Actor(1, 2, 3, Instant.EPOCH, UUID.randomUUID(), null);
        assertThrows(AuthOperationException.class, () -> new AttachmentActorContext(null, actors).revalidateLocked(user));
    }

    @Test
    void duplicateMiniHeadersAreNeverForwarded() throws Exception {
        var sessions = mock(MiniSessionService.class);
        var auth = mock(AuthApplicationService.class);
        var filter = new AuthRequestFilter(auth, null, new ObjectMapper(), sessions);
        var request = new MockHttpServletRequest("GET", "/api/v1/mini/assets");
        request.addHeader(MiniAuthController.HEADER, "one");
        request.addHeader(MiniAuthController.HEADER, "two");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilterInternal(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(401);
        verifyNoInteractions(sessions, chain);
    }

    @Test
    void auditIncludesOnlyAvailableActorAndPreservesRequestId() {
        var auth = mock(AuthApplicationService.class);
        var handler = new AuthErrorHandler(auth);
        var request = new MockHttpServletRequest();
        UUID id = AuthRequestContext.requestId(request);
        handler.handleAuthOperation(AuthOperationException.forbidden(), request);
        verify(auth).audit(null, SecurityEventType.AUTHORIZATION_REJECTED, id, "AUTH_FORBIDDEN");
        var account = mock(AuthAccount.class);
        when(account.id()).thenReturn(7L);
        request.setAttribute(AuthRequestContext.ACCOUNT_ATTRIBUTE, account);
        handler.handleAuthOperation(AuthOperationException.forbidden(), request);
        verify(auth).audit(7L, SecurityEventType.AUTHORIZATION_REJECTED, id, "AUTH_FORBIDDEN");
    }

    @Test
    void selfScopeRejectsExplicitOrganizationsToo() {
        var scope = new DataScopeGrant().scopeType(DataScopeType.SELF)
                .addOrganizationsItem(new OrganizationReference().id("4").version(1L));
        assertThrows(AuthOperationException.class,
                () -> ReflectionTestUtils.invokeMethod(AccountAdminService.class, "validateScopeReferences", scope));
        var digest = new AuthPayloadFingerprint("a".repeat(32));
        assertThat(digest.initialPasswordChange(null, "new")).isEqualTo(digest.initialPasswordChange("", "new"));
    }

    @Test
    void expiredLockWithZeroCounterStillResetsStatus() {
        var store = mock(AuthAccountStore.class);
        var encoder = mock(PasswordEncoder.class);
        var service = new AuthApplicationService(store, encoder, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), null);
        var locked = new AuthAccount(7, "user", "hash", AccountStatus.LOCKED, false, 0, Instant.EPOCH, 1, 1, Set.of());
        when(store.findByNormalizedUsername("USER")).thenReturn(Optional.of(locked));
        when(encoder.matches("fixture", "hash")).thenReturn(true);
        var cleared = mock(AuthAccount.class);
        when(store.clearFailedLogins(7, Instant.EPOCH)).thenReturn(cleared);
        assertThat(service.authenticate("user", "fixture", UUID.randomUUID())).isSameAs(cleared);
    }

    @Test
    void scopeWithNoExplicitReferencesIsAllowedForSelf() {
        var scope = new DataScopeGrant().scopeType(DataScopeType.SELF)
                .organizations(Set.of()).warehouses(Set.of());
        assertThatCode(() -> ReflectionTestUtils.invokeMethod(AccountAdminService.class,
                "validateScopeReferences", scope)).doesNotThrowAnyException();
    }

    @Test
    void disabledIdentityCannotCorrectPhoneOrUnbindAnotherUser() {
        var auth = mock(AuthApplicationService.class);
        var db = mock(JdbcTemplate.class);
        var now = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        var disabled = new AuthAccount(1, "user", "hash", AccountStatus.DISABLED, false, 0, null, 1, 1, Set.of());
        var employee = new AuthAccount(1, "user", "hash", AccountStatus.ENABLED, false, 0, null, 1, 1, Set.of(Role.EMPLOYEE));
        var session = mock(AuthSession.class);
        when(session.accountId()).thenReturn(1L);
        when(session.authEpoch()).thenReturn(1L);
        when(session.authorizationVersion()).thenReturn(1L);
        when(session.absoluteExpiresAt()).thenReturn(Instant.EPOCH.plusSeconds(60));
        var phones = new MiniPhoneCorrectionService(db, null, auth, null, now, new ObjectMapper());
        var bindings = new MiniBindingService(db, null, null, auth, null, now);
        for (var account : List.of(disabled, employee)) {
            when(auth.requireCurrentAccount(1)).thenReturn(account);
            String code = account == disabled ? "AUTH_SESSION_INVALID" : "AUTH_FORBIDDEN";
            assertThat(assertThrows(AuthOperationException.class, () -> phones.correct(
                    1, 2, 0, "fixture", "PC", "reason", "key", session, UUID.randomUUID())).code()).isEqualTo(code);
            assertThat(assertThrows(AuthOperationException.class, () -> ReflectionTestUtils.invokeMethod(
                    bindings, "requireUnbindAuthority", 1L, null, null, session, 2L)).code()).isEqualTo(code);
        }
        verify(db, never()).update(anyString(), any(Object[].class));
    }
}
