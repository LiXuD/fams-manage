package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class MiniSessionRevalidationTest {
    @ParameterizedTest
    @CsvSource({"changed,ENABLED", "original,DISABLED", "original,LOCKED"})
    void lockedBindingAndAccountMustStillBeEligible(String lockedHash, AccountStatus status) throws Exception {
        var db = mock(JdbcTemplate.class);
        var auth = mock(AuthApplicationService.class);
        var fingerprint = mock(AuthPayloadFingerprint.class);
        var service = new MiniSessionService(db, auth, fingerprint, Clock.systemUTC());
        var identity = new MiniWechatIdentityPort.Identity("app", "user");
        when(fingerprint.fingerprint("mini-identity/v1", "app", "user")).thenReturn("original");
        when(db.queryForList(contains("FROM fams_system_account"), eq(Long.class), eq(2L))).thenReturn(List.of(2L));
        binding(db, "identity_hash = ?", "original", "original");
        binding(db, "WHERE id = ?", 1L, lockedHash);
        var account = mock(AuthAccount.class);
        when(account.status()).thenReturn(status);
        when(auth.requireCurrentAccount(2)).thenReturn(account);
        var error = org.junit.jupiter.api.Assertions.assertThrows(AuthOperationException.class,
                () -> service.start(identity, UUID.randomUUID()));
        assertThat(error.code()).isEqualTo("AUTH_SESSION_INVALID");
        verify(db, never()).update(any(String.class), any(Object[].class));
        verify(auth, org.mockito.Mockito.times("original".equals(lockedHash) ? 1 : 0)).requireCurrentAccount(2);
    }

    private void binding(JdbcTemplate db, String predicate, Object argument, String hash) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong(1)).thenReturn(1L);
        when(row.getLong(2)).thenReturn(2L);
        when(row.getString(3)).thenReturn(hash);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains(predicate), ArgumentMatchers.<RowMapper<?>>any(), eq(argument));
    }

    @Test
    void missingSessionOrDeletedAccountRejectsBeforeSessionRefresh() throws Exception {
        var db = mock(JdbcTemplate.class);
        var auth = mock(AuthApplicationService.class);
        var fingerprint = mock(AuthPayloadFingerprint.class);
        var service = new MiniSessionService(db, auth, fingerprint, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        String token = "a".repeat(43);
        when(fingerprint.fingerprint("mini-session/v1", token)).thenReturn("hash");
        assertThrows(AuthOperationException.class, () -> service.requireCurrent(token));
        var row = mock(ResultSet.class);
        when(row.getLong(1)).thenReturn(2L);
        when(row.getLong(2)).thenReturn(1L);
        when(row.getLong(3)).thenReturn(9L);
        when(row.getTimestamp(6)).thenReturn(Timestamp.from(Instant.EPOCH.plusSeconds(60)));
        when(row.getTimestamp(7)).thenReturn(Timestamp.from(Instant.EPOCH.plusSeconds(3600)));
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("FROM fams_mini_session"), ArgumentMatchers.<RowMapper<?>>any(), eq("hash"));
        assertThrows(AuthOperationException.class, () -> service.requireCurrent(token));
        verifyNoInteractions(auth);
        when(db.queryForList(contains("FROM fams_system_account"), eq(Long.class), eq(2L))).thenReturn(List.of(2L));
        binding(db, "WHERE id = ?", 1L, "hash");
        var account = mock(AuthAccount.class);
        when(account.id()).thenReturn(3L, 2L);
        when(auth.requireCurrentAccount(2)).thenReturn(account);
        for (int i = 0; i < 2; i++) {
            assertThrows(AuthOperationException.class, () -> service.requireCurrent(token));
        }
        verify(db, never()).update(any(String.class), any(Object[].class));
    }
}
