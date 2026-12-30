package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.MiniUnbindRequest;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;

class MiniBindingBranchTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final MiniEmployeeIdentityPort employees = mock(MiniEmployeeIdentityPort.class);
    private final MiniSessionService sessions = mock(MiniSessionService.class);
    private final AuthApplicationService auth = mock(AuthApplicationService.class);
    private final AuthPayloadFingerprint fingerprint = mock(AuthPayloadFingerprint.class);
    private final MiniWechatIdentityPort.Identity identity = mock(MiniWechatIdentityPort.Identity.class);
    private final MiniBindingService service = new MiniBindingService(db, employees, sessions, auth,
            fingerprint, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

    @BeforeEach
    void currentAccount() {
        when(fingerprint.fingerprint("mini-challenge/v1", "token")).thenReturn("challenge");
        when(db.queryForList(contains("SELECT employee_id"), eq(Long.class), eq(1L))).thenReturn(List.of(2L));
        var account = mock(AuthAccount.class);
        when(account.status()).thenReturn(AccountStatus.ENABLED);
        when(auth.requireCurrentAccount(1L)).thenReturn(account);
    }

    @Test
    void unknownAndConcurrentlyRemovedChallengeAreRejectedEqually() {
        assertRejected("MINI_BINDING_PROOF_INVALID");
        candidate();
        assertRejected("MINI_BINDING_PROOF_INVALID");
        verify(db).query(contains("FROM fams_mini_binding_challenge"), ArgumentMatchers.<RowMapper<?>>any(), eq("challenge"));
    }

    @Test
    void completedReplayRequiresTheExactBindingEvenForLegacyNullIds() throws Exception {
        activeBinding();
        challenge("COMPLETED", 99L);
        assertRejected("MINI_BINDING_CONFLICT");
        challenge("COMPLETED", null);
        assertRejected("MINI_BINDING_CONFLICT");
    }

    @Test
    void firstBindingMustNotReplaceAnExistingBinding() throws Exception {
        challenge("SENT", null);
        activeBinding();
        assertRejected("MINI_BINDING_CONFLICT");
    }

    @Test
    void invisibleInsertAbortsBeforeCompletingChallenge() throws Exception {
        challenge("SENT", null);
        assertThatThrownBy(this::bind).isInstanceOf(IllegalStateException.class).hasMessage("Binding insert failed");
        verify(db).update(startsWith("INSERT INTO fams_mini_binding ("), any(Object[].class));
        verify(db, never()).update(contains("SET state = 'COMPLETED'"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"false,7,2", "true,8,2", "true,7,3"})
    void staleUnbindNeverRevokesCurrentBinding(boolean present, long expectedId, long version) throws Exception {
        if (present) {
            activeBinding();
        }
        var session = mock(AuthSession.class);
        when(session.accountId()).thenReturn(1L);
        when(session.absoluteExpiresAt()).thenReturn(Instant.EPOCH.plusSeconds(60));
        var error = assertThrows(AuthOperationException.class, () -> service.unbind(1, 1, expectedId,
                version, "key", "reason", "PC", null, session, UUID.randomUUID()));
        assertThat(error.code()).isEqualTo("AUTH_VERSION_CONFLICT");
        verify(db, never()).update(contains("SET revoked_at"), any(Object[].class));
    }

    private void bind() {
        service.bind("token", "device", "code", "key", identity, UUID.randomUUID());
    }

    private void assertRejected(String code) {
        assertThat(assertThrows(AuthOperationException.class, this::bind).code()).isEqualTo(code);
        verify(db, never()).update(startsWith("INSERT INTO fams_mini_binding ("), any(Object[].class));
    }

    private void candidate() {
        when(db.queryForList(contains("FROM fams_mini_binding_challenge"), eq(Long.class), eq("challenge")))
                .thenReturn(List.of(1L));
    }

    private void activeBinding() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong(1)).thenReturn(7L);
        when(row.getLong(2)).thenReturn(2L);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("SELECT id, version"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
    }

    private void challenge(String state, Long completedId) throws Exception {
        candidate();
        when(employees.isCurrent(2, 1)).thenReturn(true);
        when(sessions.identityHash(identity)).thenReturn("identity");
        when(fingerprint.fingerprint("mini-device/v1", "device")).thenReturn("deviceHash");
        when(fingerprint.fingerprint("mini-otp/v1", "challenge", "code")).thenReturn("proof");
        when(fingerprint.fingerprint("mini-employee-limit/v1", "1")).thenReturn("quota");
        var quota = mock(ResultSet.class);
        doAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(quota, 0))
                .when(db).queryForObject(contains("SELECT requests"), ArgumentMatchers.<RowMapper<?>>any(), eq("quota"));
        var row = mock(ResultSet.class);
        when(row.getLong(1)).thenReturn(1L);
        when(row.getString(2)).thenReturn("identity");
        when(row.getString(3)).thenReturn("deviceHash");
        when(row.getString(4)).thenReturn("proof");
        when(row.getString(5)).thenReturn("BIND");
        when(row.getString(6)).thenReturn(state);
        when(row.getTimestamp(7)).thenReturn(Timestamp.from(Instant.EPOCH.plusSeconds(60)));
        when(row.getObject(8, Long.class)).thenReturn(completedId);
        when(row.getString(9)).thenReturn("key");
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("FROM fams_mini_binding_challenge"), ArgumentMatchers.<RowMapper<?>>any(), eq("challenge"));
    }

    @ParameterizedTest
    @CsvSource({"false,false,0", "true,false,0", "true,true,1"})
    void missingEmployeeAccountOrDisabledIdentityHasSamePublicError(
            boolean known, boolean linked, int accountQuota) throws Exception {
        when(fingerprint.fingerprint("mini-device/v1", "device")).thenReturn("deviceHash");
        when(fingerprint.fingerprint("mini-employee-limit/v1", "1")).thenReturn("quota");
        var quota = mock(ResultSet.class);
        doAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(quota, 0))
                .when(db).queryForObject(contains("SELECT requests"), ArgumentMatchers.<RowMapper<?>>any(),
                        any(String.class));
        when(employees.findEmployee("employee")).thenReturn(known ? Optional.of(2L) : Optional.empty());
        when(db.queryForList(contains("SELECT id FROM fams_system_account"), eq(Long.class), eq(2L)))
                .thenReturn(linked ? List.of(1L) : List.of());
        when(employees.verify(2L, "phone")).thenReturn(Optional.of(1L));
        when(auth.requireCurrentAccount(1L).status()).thenReturn(AccountStatus.DISABLED);
        var error = assertThrows(AuthOperationException.class,
                () -> service.prepare("employee", "phone", "device", "BIND", identity, UUID.randomUUID()));
        assertThat(error.code()).isEqualTo("MINI_BINDING_PROOF_INVALID");
        verify(db, org.mockito.Mockito.times(accountQuota)).update(contains("requests = requests + 1"),
                any(Timestamp.class), eq("quota"));
        verify(sessions, never()).identityHash(identity);
    }

    @ParameterizedTest
    @CsvSource({"false,4,5", "true,5,1"})
    void fifthFailureLocksAndExactExpiryRestartsCounter(boolean expired, int failures, int expected) throws Exception {
        challenge("SENT", null);
        when(employees.isCurrent(2, 1)).thenReturn(false);
        var quota = mock(ResultSet.class);
        when(quota.getInt(3)).thenReturn(failures);
        when(quota.getTimestamp(4)).thenReturn(expired ? Timestamp.from(Instant.EPOCH) : null);
        doAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(quota, 0))
                .when(db).queryForObject(contains("SELECT requests"), ArgumentMatchers.<RowMapper<?>>any(), eq("quota"));
        assertRejected("MINI_BINDING_PROOF_INVALID");
        Timestamp until = expired ? null : Timestamp.from(Instant.EPOCH.plusSeconds(1800));
        verify(db).update(contains("SET failures = ?"), eq(expected), eq(until), eq("quota"));
    }

    @Test
    void activeLockRejectsBeforeFailureCounterCanChange() throws Exception {
        challenge("SENT", null);
        var quota = mock(ResultSet.class);
        when(quota.getTimestamp(4)).thenReturn(Timestamp.from(Instant.EPOCH.plusSeconds(1)));
        doAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(quota, 0))
                .when(db).queryForObject(contains("SELECT requests"), ArgumentMatchers.<RowMapper<?>>any(), eq("quota"));
        assertRejected("MINI_BINDING_RATE_LIMITED");
        verify(db, never()).update(contains("SET failures = ?"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"DISABLED,SENT", "ENABLED,EXPIRED"})
    void disabledAccountOrObsoleteChallengeRejectsEvenMatchingProof(AccountStatus status, String state)
            throws Exception {
        challenge(state, null);
        when(auth.requireCurrentAccount(1).status()).thenReturn(status);
        assertRejected("MINI_BINDING_PROOF_INVALID");
        verify(db).update(contains("SET failures = ?"), eq(1), org.mockito.Mockito.isNull(), eq("quota"));
    }

    @ParameterizedTest
    @CsvSource({"1,1", "2,0"})
    void matchingIdentityCanOnlyReachBindingCheckForItsOwner(long owner, int checks) throws Exception {
        challenge("SENT", null);
        activeBinding();
        when(db.queryForList(contains("SELECT account_id FROM fams_mini_binding"), eq(Long.class), eq("identity")))
                .thenReturn(List.of(owner));
        assertRejected("MINI_BINDING_CONFLICT");
        verify(db, org.mockito.Mockito.times(checks)).query(contains("SELECT id, version"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
    }

    @Test
    void expiredDeviceLockAtExactBoundaryAllowsQuotaConsumption() throws Exception {
        when(fingerprint.fingerprint("mini-device/v1", "device")).thenReturn("deviceHash");
        var quota = mock(ResultSet.class);
        when(quota.getTimestamp(4)).thenReturn(Timestamp.from(Instant.EPOCH));
        doAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(quota, 0))
                .when(db).queryForObject(contains("SELECT requests"), ArgumentMatchers.<RowMapper<?>>any(),
                        eq("deviceHash"));
        var error = assertThrows(AuthOperationException.class,
                () -> service.prepare("missing", "phone", "device", "BIND", identity, UUID.randomUUID()));
        assertThat(error.code()).isEqualTo("MINI_BINDING_PROOF_INVALID");
        verify(db).update(contains("requests = requests + 1"), eq(Timestamp.from(Instant.EPOCH)), eq("deviceHash"));
    }

    @ParameterizedTest
    @CsvSource({"0,reason,method,404", "1,' ',method,400", "1,reason,' ',400"})
    void adminUnbindRequiresPositiveAccountAndDocumentedBasis(String id, String reason, String method, int status) {
        var request = new MockHttpServletRequest();
        var account = mock(AuthAccount.class);
        when(account.roles()).thenReturn(Set.of(Role.SYSTEM_ADMIN));
        request.setAttribute(AuthRequestContext.ACCOUNT_ATTRIBUTE, account);
        var controller = new MiniBindingController(service, null, null, request, "");
        var input = new MiniUnbindRequest().reason(reason).verificationMethod(method);
        var error = assertThrows(AuthOperationException.class,
                () -> controller.adminMiniUnbind(id, "key", 1L, "csrf", input));
        assertThat(error.status()).isEqualTo(status);
        verify(db, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void activeDeviceLockStopsBeforeEmployeeLookup() throws Exception {
        when(fingerprint.fingerprint("mini-device/v1", "device")).thenReturn("deviceHash");
        var quota = mock(ResultSet.class);
        when(quota.getTimestamp(4)).thenReturn(Timestamp.from(Instant.EPOCH.plusSeconds(1)));
        doAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(quota, 0))
                .when(db).queryForObject(contains("SELECT requests"), ArgumentMatchers.<RowMapper<?>>any(),
                        eq("deviceHash"));
        var error = assertThrows(AuthOperationException.class,
                () -> service.prepare("missing", "phone", "device", "BIND", identity, UUID.randomUUID()));
        assertThat(error.code()).isEqualTo("MINI_BINDING_RATE_LIMITED");
        verifyNoInteractions(employees);
    }

    @Test
    void clockRollbackAfterExpiryCheckPreservesFailureHistory() throws Exception {
        challenge("SENT", null);
        var quota = mock(ResultSet.class);
        var deadline = Instant.EPOCH.plusSeconds(10);
        when(quota.getTimestamp(4)).thenReturn(Timestamp.from(deadline));
        when(quota.getInt(3)).thenReturn(5);
        doAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(quota, 0))
                .when(db).queryForObject(contains("SELECT requests"), ArgumentMatchers.<RowMapper<?>>any(), eq("quota"));
        var clock = mock(Clock.class);
        var rolledBack = deadline.minusSeconds(1);
        when(clock.instant()).thenReturn(deadline);
        // Simulate the wall clock moving back while the employee version is being revalidated.
        when(employees.isCurrent(2, 1)).thenAnswer(call -> {
            when(clock.instant()).thenReturn(rolledBack);
            return false;
        });
        var binding = new MiniBindingService(db, employees, sessions, auth, fingerprint, clock);
        var error = assertThrows(AuthOperationException.class,
                () -> binding.bind("token", "device", "code", "key", identity, UUID.randomUUID()));
        assertThat(error.code()).isEqualTo("MINI_BINDING_PROOF_INVALID");
        verify(db).update(contains("SET failures = ?"), eq(6), eq(Timestamp.from(rolledBack.plusSeconds(1800))), eq("quota"));
        verify(db, never()).update(startsWith("INSERT INTO fams_mini_binding ("), any(Object[].class));
    }
}
