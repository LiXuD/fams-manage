package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

class OperationLogRevocationTest {
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final AuthAccountStore accounts = mock(AuthAccountStore.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final OperationLogAccess access = new OperationLogAccess(request, accounts, db,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

    @BeforeEach
    void capturedAdmin() {
        request.setAttribute(AuthRequestContext.ACCOUNT_ATTRIBUTE, account(Role.SYSTEM_ADMIN, false, 3));
        request.setAttribute(AuthRequestContext.SESSION_ATTRIBUTE,
                new AuthSession(1, 2, 3, "token", Instant.MAX, Instant.MAX, false));
    }

    @Test
    void vanishedRowCannotUseCapturedAdministrator() {
        denied("AUTH_SESSION_INVALID");
        verifyNoInteractions(accounts);
    }

    @ParameterizedTest
    @CsvSource({"SYSTEM_ADMIN,true,3,AUTH_SESSION_INVALID", "SYSTEM_ADMIN,false,4,AUTH_SESSION_INVALID",
            "EMPLOYEE,false,3,AUTH_FORBIDDEN", "AUDIT_READ_ONLY,false,3,AUTH_FORBIDDEN"})
    void rechecksCurrentPrivilegesAndSession(Role role, boolean reset, long version, String code) {
        locked(account(role, reset, version));
        when(accounts.loadPermissions(1)).thenReturn(permissions(List.of()));
        denied(code);
    }

    @Test
    void auditorLosesAccessImmediatelyAfterPermissionRemoval() {
        locked(account(Role.AUDIT_READ_ONLY, false, 3));
        when(accounts.loadPermissions(1)).thenReturn(permissions(List.of("SYSTEM_OPERATION_LOG")),
                permissions(List.of()));
        assertThat(access.require()).isEqualTo(1);
        denied("AUTH_FORBIDDEN");
    }

    private void locked(AuthAccount account) {
        when(db.queryForList(contains("FOR UPDATE"), eq(Long.class), eq(1L))).thenReturn(List.of(1L));
        when(accounts.findById(1)).thenReturn(Optional.of(account));
    }

    private PermissionSnapshot permissions(List<String> fields) {
        return new PermissionSnapshot("1", List.of(), List.of(), fields, 3, List.of());
    }

    private AuthAccount account(Role role, boolean reset, long version) {
        return new AuthAccount(1, "reader", "", AccountStatus.ENABLED, reset, 0, null, 2, version, Set.of(role));
    }

    private void denied(String code) {
        assertThat(assertThrows(AuthOperationException.class, access::require).code()).isEqualTo(code);
    }
}
