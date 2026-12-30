package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.MiniBindingVerifyRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

class RevokedMiniBindingTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AuthApplicationService auth = mock(AuthApplicationService.class);
    private final MiniSessionService mini = mock(MiniSessionService.class);
    private final MiniBindingService bindings = new MiniBindingService(db, null, mini, auth, null,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

    @ParameterizedTest
    @CsvSource({"2,7,7", "1,7,", "1,7,8"})
    void miniSessionMustMatchBothAccountAndRequestedBinding(long id, String binding, Long expected) {
        locked();
        var current = new MiniSessionService.Current(account(id), binding, 1, Instant.MAX, Instant.MAX);
        when(mini.requireCurrent("mini")).thenReturn(current);
        reject("AUTH_SESSION_INVALID", () -> unbind(1, expected, "mini", null));
    }

    @Test
    void desktopUnbindRequiresCurrentSessionAndAdministrativeScopeForAnotherAccount() {
        reject("MINI_BINDING_PROOF_INVALID", () -> unbind(1, 7L, null, null));
        locked();
        reject("AUTH_SESSION_INVALID", () -> unbind(1, 7L, null, null));
        reject("AUTH_SESSION_INVALID", () -> unbind(1, 7L, null, session(2)));
        reject("AUTH_FORBIDDEN", () -> unbind(2, 7L, null, session(1)));
        verify(db, never()).update(contains("SET revoked_at"), any(Object[].class));
    }

    @Test
    void staleVersionAndUnavailableWechatAreRejectedBeforeBinding() {
        var beans = new StaticListableBeanFactory();
        var controller = new MiniBindingController(bindings, beans.getBeanProvider(MiniWechatIdentityPort.class),
                null, new MockHttpServletRequest(), "支持");
        var input = new MiniBindingVerifyRequest().deviceId(UUID.randomUUID()).code("code");
        reject("AUTH_VERSION_CONFLICT", () -> controller.miniVerifyBinding("key", 1L, input));
        reject("MINI_WECHAT_UNAVAILABLE", () -> controller.miniVerifyBinding("key", 0L, input));
        beans.addBean("wechat", mock(MiniWechatIdentityPort.class));
        reject("MINI_WECHAT_UNAVAILABLE", () -> controller.miniVerifyBinding("key", 0L, input.code(" ")));
        reject("MINI_WECHAT_UNAVAILABLE", () -> controller.miniVerifyBinding("key", 0L, input.code("code")));
        var invalid = new MiniBindingController(bindings, null, null, null, "字".repeat(501));
        assertThrows(IllegalArgumentException.class, invalid::validateConfiguration);
    }

    private void locked() {
        when(db.queryForList(contains("SELECT employee_id"), eq(Long.class), eq(1L))).thenReturn(List.of(5L));
        when(db.queryForList(contains("SELECT employee_id"), eq(Long.class), eq(2L))).thenReturn(List.of(6L));
        when(auth.requireCurrentAccount(1)).thenReturn(account(1));
    }

    private AuthAccount account(long id) {
        return new AuthAccount(id, "employee", "", AccountStatus.ENABLED, false, 0, null, 2, 3, Set.of(Role.EMPLOYEE));
    }

    private AuthSession session(long account) {
        return new AuthSession(account, 2, 3, "csrf", Instant.MAX, Instant.MAX, false);
    }

    private void unbind(long account, Long expected, String token, AuthSession session) {
        bindings.unbind(1, account, expected, 1, "key", "说明", "session", token, session, UUID.randomUUID());
    }

    private void reject(String code, Runnable action) {
        assertThat(assertThrows(AuthOperationException.class, action::run).code()).isEqualTo(code);
    }
}
