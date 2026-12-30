package com.fams.auth;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.SystemAccountStatusChangeRequest.ActionEnum;
import org.junit.jupiter.params.provider.CsvSource;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.ObjectMapper;

class AccountRoleChangeBoundaryTest {
    private static final Instant NOW = Instant.EPOCH;
    private final AccountAdminRepository repository = mock(AccountAdminRepository.class);
    private final AuthPayloadFingerprint fingerprint = mock(AuthPayloadFingerprint.class);
    private final AuthApplicationService audit = mock(AuthApplicationService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final AccountAdminService service = new AccountAdminService(repository, mock(PasswordEncoder.class),
            fingerprint, audit, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), events);
    private final UUID request = UUID.randomUUID();

    @BeforeEach
    void existingAccount() {
        when(repository.findAccount(2)).thenReturn(account(3), account(4));
        when(fingerprint.fingerprint(any(String[].class))).thenReturn("digest");
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"ASSET_ADMIN", "WAREHOUSE_OPERATOR", "EMPLOYEE"})
    void onlyDutyRolesRefreshWorkforceAvailability(Role role) {
        when(repository.insertRole(2, role, 1, NOW)).thenReturn(1);
        when(repository.advanceRoleVersion(2, 3, 1, NOW)).thenReturn(1);
        when(repository.insertIdempotency(eq(1L), eq("grantSystemAccountRole"), eq("key"), eq("digest"), eq(200),
                anyString(), eq(2L), eq(4L), eq(NOW), eq(NOW.plusSeconds(86400)))).thenReturn(1);
        var account = service.changeRole(1, 2, 3, role, "new assignment", "key", request, true);
        assertThat(account.getVersion()).isEqualTo(4L);
        if (role == Role.EMPLOYEE) {
            verifyNoInteractions(events);
        } else {
            verify(events).publishEvent(any(WorkforceAvailabilityChanged.class));
        }
    }

    @Test
    void missingRoleCannotRevealAuthorizationDetails() {
        assertThatThrownBy(() -> service.getAuthorization(2, Role.ASSET_ADMIN))
                .isInstanceOf(AuthOperationException.class);
        verifyNoInteractions(events, audit);
    }

    @Test
    void failedInsertPreventsAuditAndAvailabilityChange() {
        assertThatThrownBy(() -> grant()).isInstanceOf(IllegalStateException.class)
                .hasMessage("Account administration write did not affect one row.");
        verifyNoInteractions(events, audit);
    }

    @Test
    void concurrentVersionChangePreventsAuditAndAvailabilityChange() {
        when(repository.insertRole(2, Role.ASSET_ADMIN, 1, NOW)).thenReturn(1);
        assertThatThrownBy(() -> grant()).isInstanceOf(AuthOperationException.class);
        verify(repository).advanceRoleVersion(2, 3, 1, NOW);
        verifyNoInteractions(events, audit);
    }

    private void grant() {
        service.changeRole(1, 2, 3, Role.ASSET_ADMIN, "assignment", "key", request, true);
    }

    private SystemAccountAdminRow account(long version) {
        return new SystemAccountAdminRow(2, "user", 4, AccountStatus.ENABLED, version, false, 0, NOW, NOW);
    }

    @ParameterizedTest
    @CsvSource({"DISABLED,0", "ACTIVE,1"})
    void inactiveOrAlreadyLinkedEmployeeCannotGetAnotherAccount(String status, int linked) {
        when(repository.findEmployee(4)).thenReturn(new EmployeeAdminRow(4, status, 2));
        when(repository.countByEmployeeId(4)).thenReturn(linked);
        var error = assertThrows(AuthOperationException.class,
                () -> service.createAccount(1, "user", 4, 2, "fixture", "key", request));
        assertThat(error.code()).isEqualTo("AUTH_RELATION_CONFLICT");
        verifyNoInteractions(events, audit);
    }

    @Test
    void replayedStatusAndRevocationReturnRecordedVersionsWithoutReapplying() {
        when(repository.findIdempotency(1, "changeSystemAccountStatus", "status"))
                .thenReturn(new AdminIdempotencyRow("digest", 200, "{\"version\":4}", 2L, 4L));
        when(repository.findIdempotency(1, "revokeSystemAccountAuthorization", "revoke"))
                .thenReturn(new AdminIdempotencyRow("digest", 200, "{\"version\":6}", 2L, 6L));
        assertThat(service.changeStatus(1, 2, 3, ActionEnum.DISABLE, "reason", "status", request)
                .getVersion()).isEqualTo(4);
        assertThat(service.revokeAuthorization(1, 2, Role.EMPLOYEE, 5, "reason", "revoke", request)
                .getVersion()).isEqualTo(6);
        verify(repository, never()).findAccount(2);
        verifyNoInteractions(events, audit);
    }

    @Test
    void alreadyEnabledAndAlreadyRevokedRejectWithoutEvents() {
        when(repository.countRole(2, Role.EMPLOYEE)).thenReturn(1);
        var revoked = mock(AuthorizationAdminRow.class);
        when(revoked.status()).thenReturn("REVOKED");
        when(revoked.generation()).thenReturn(5L);
        when(repository.findCurrentAuthorization(2, Role.EMPLOYEE)).thenReturn(revoked);
        var status = assertThrows(AuthOperationException.class,
                () -> service.changeStatus(1, 2, 3, ActionEnum.ENABLE, "reason", "status", request));
        assertThat(status.code()).isEqualTo("AUTH_STATE_CONFLICT");
        var revoke = assertThrows(AuthOperationException.class,
                () -> service.revokeAuthorization(1, 2, Role.EMPLOYEE, 5, "reason", "revoke", request));
        assertThat(revoke.code()).isEqualTo("AUTH_STATE_CONFLICT");
        verifyNoInteractions(events, audit);
    }

    @Test
    void unlockAdvancesVersionOnceAndRejectsSecondKey() {
        var locked = new SystemAccountAdminRow(2, "user", 4, AccountStatus.LOCKED, 3, false, 5, NOW, NOW);
        when(repository.findAccount(2)).thenReturn(locked, account(4));
        when(repository.updateStatus(2, 3, AccountStatus.ENABLED, 1, NOW)).thenReturn(1);
        when(repository.insertIdempotency(eq(1L), eq("changeSystemAccountStatus"), eq("key"), eq("digest"),
                eq(200), anyString(), eq(2L), eq(4L), eq(NOW), eq(NOW.plusSeconds(86400)))).thenReturn(1);
        var result = service.changeStatus(1, 2, 3, ActionEnum.UNLOCK, "reason", "key", request);
        assertThat(result.getVersion()).isEqualTo(4);
        assertThat(result.getStatus().name()).isEqualTo("ENABLED");
        var error = assertThrows(AuthOperationException.class,
                () -> service.changeStatus(1, 2, 4, ActionEnum.UNLOCK, "reason", "other", request));
        assertThat(error.code()).isEqualTo("AUTH_STATE_CONFLICT");
        verify(repository, never()).updateStatus(2, 4, AccountStatus.ENABLED, 1, NOW);
        verify(events).publishEvent(any(WorkforceAvailabilityChanged.class));
    }

    @ParameterizedTest
    @CsvSource({"0,AUTH_STATE_CONFLICT", "1,AUTH_VERSION_CONFLICT"})
    void missingGrantCannotBeRevoked(long version, String code) {
        when(repository.countRole(2, Role.EMPLOYEE)).thenReturn(1);
        var failure = assertThrows(AuthOperationException.class,
                () -> service.revokeAuthorization(1, 2, Role.EMPLOYEE, version, "reason", "key", request));
        assertThat(failure.code()).isEqualTo(code);
        verifyNoInteractions(audit, events);
    }

    @Test
    void resetReplayDoesNotAdvanceCredentialsTwice() {
        when(repository.findIdempotency(1, "resetInitialPassword", "key"))
                .thenReturn(new AdminIdempotencyRow("digest", 200, "{\"version\":4}", 2L, 4L));
        assertThat(service.resetInitialPassword(1, 2, 3, "fixture", "reason", "key", request)
                .getVersion()).isEqualTo(4);
        verify(repository, never()).findAccount(2);
        verifyNoInteractions(audit, events);
    }
}
