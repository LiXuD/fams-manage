package com.fams.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.MiniPhoneCorrectionRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PhoneCorrectionGuardTest {
    @Test
    void rejectMissingVerificationOrInvalidEmployeeIdBeforeService() {
        var service = mock(MiniPhoneCorrectionService.class);
        var controller = new MiniPhoneCorrectionController(service, null);
        var input = new MiniPhoneCorrectionRequest().reason(" ").verificationMethod("method");
        reject("INVALID_REQUEST", () -> controller.correctMiniEmployeePhone("1", "key", "csrf", 0L, input));
        input.reason("reason").verificationMethod(" ");
        reject("INVALID_REQUEST", () -> controller.correctMiniEmployeePhone("1", "key", "csrf", 0L, input));
        input.verificationMethod("method");
        reject("AUTH_EMPLOYEE_NOT_FOUND", () -> controller.correctMiniEmployeePhone("0", "key", "csrf", 0L, input));
        verifyNoInteractions(service);
    }

    @Test
    void checkSessionOwnerAndRoleAfterLockingBeforeCorrection() {
        var auth = mock(AuthApplicationService.class);
        var employees = mock(MiniPhoneCorrectionPort.class);
        var service = new MiniPhoneCorrectionService(mock(org.springframework.jdbc.core.JdbcTemplate.class),
                employees, auth, null, Clock.systemUTC(), null);
        when(auth.requireCurrentAccount(1)).thenReturn(new AuthAccount(1, "staff", "", AccountStatus.ENABLED,
                false, 0, null, 1, 1, Set.of(Role.EMPLOYEE)));
        reject("AUTH_SESSION_INVALID", () -> correct(service, null));
        reject("AUTH_SESSION_INVALID", () -> correct(service, session(2)));
        reject("AUTH_FORBIDDEN", () -> correct(service, session(1)));
        verifyNoInteractions(employees);
    }

    private AuthSession session(long id) {
        return new AuthSession(id, 1, 1, "csrf", Instant.MAX, Instant.MAX, false);
    }

    private void correct(MiniPhoneCorrectionService service, AuthSession session) {
        service.correct(1, 2, 3, "test", "method", "reason", "key", session, UUID.randomUUID());
    }

    private void reject(String code, Runnable action) {
        assertThat(assertThrows(AuthOperationException.class, action::run).code()).isEqualTo(code);
    }
}
