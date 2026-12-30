package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class AttachmentCleanupBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AttachmentStorage storage = mock(AttachmentStorage.class);
    private final AttachmentCleanupService cleanup = new AttachmentCleanupService(db, storage,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), mock(PlatformTransactionManager.class));

    @Test
    void cleanupMustBeIndependentWhileObjectGuardRequiresTransaction() {
        assertThatThrownBy(() -> cleanup.deletePending(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cleanup.expireDrafts(1001)).isInstanceOf(IllegalArgumentException.class);
        var guard = new AttachmentObjectGuard(db, storage);
        assertThatThrownBy(() -> guard.lock(UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
        boolean prior = TransactionSynchronizationManager.isActualTransactionActive();
        try {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            assertThatThrownBy(() -> cleanup.expireDrafts(1)).isInstanceOf(IllegalArgumentException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(prior);
        }
        verifyNoInteractions(db, storage);
    }

    @Test
    void missingJobAndUncommittedSoftDeleteNeverReachStorage() {
        String object = UUID.randomUUID().toString();
        when(db.queryForList(contains("ORDER BY next_attempt_at"), eq(String.class), eq(Instant.EPOCH), eq(1)))
                .thenReturn(List.of(object));
        assertThat(cleanup.deletePending(1)).isZero();
        when(db.queryForList(contains("SELECT attempts"), eq(Integer.class), eq(object), eq(Instant.EPOCH)))
                .thenReturn(List.of(1));
        assertThatThrownBy(() -> cleanup.deletePending(1))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("committed soft deletion");
        verifyNoInteractions(storage);
    }

    @Test
    void losingExpiryRaceDoesNotScheduleDeletionOrBumpReceiptVersion() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong("business_id")).thenReturn(2L);
        when(row.getString("object_id")).thenReturn(UUID.randomUUID().toString());
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0))).when(db)
                .query(contains("SELECT a.object_id,a.business_id"), ArgumentMatchers.<RowMapper<?>>any(),
                        any(Object[].class));
        when(db.queryForList(contains("SELECT version FROM fams_inbound_receipt"), eq(Long.class), eq(2L)))
                .thenReturn(List.of(3L));
        assertThat(cleanup.expireDrafts(1)).isZero();
        verify(db).update(startsWith("UPDATE fams_attachment SET deleted_at"), any(Object[].class));
        verify(db, never()).update(startsWith("UPDATE fams_inbound_receipt"), any(Object[].class));
        verify(db, never()).update(startsWith("INSERT"), any(Object[].class));
        verifyNoInteractions(storage);
    }
}
