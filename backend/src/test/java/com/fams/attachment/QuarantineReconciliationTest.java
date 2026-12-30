package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class QuarantineReconciliationTest {
    private static final Instant NOW = Instant.parse("2026-01-02T00:00:00Z");
    private static final Instant CUTOFF = NOW.minusSeconds(86400);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AttachmentStorage storage = mock(AttachmentStorage.class);
    private final AttachmentObjectGuard guard = mock(AttachmentObjectGuard.class);
    @TempDir
    Path root;

    @Test
    void rejectInvalidLimitsAndExistingTransactionsBeforeEnumerating() {
        var service = service();
        assertThatThrownBy(() -> service.removeOrphans(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.removeOrphans(1001)).isInstanceOf(IllegalArgumentException.class);
        boolean active = TransactionSynchronizationManager.isActualTransactionActive();
        try {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            assertThatThrownBy(() -> service.removeOrphans(1)).isInstanceOf(IllegalArgumentException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(active);
        }
        verifyNoInteractions(db, storage, guard);
    }

    @Test
    void batchCountsOnlySuccessfulRemovalsAndIgnoresRecentOrUnrecognizedEntries() throws Exception {
        Files.createDirectory(root.resolve(UUID.randomUUID().toString()));
        Files.createFile(root.resolve("unknown"));
        Files.createFile(root.resolve("1-1-1-1-1"));
        create(CUTOFF.plusSeconds(1));
        var kept = create(CUTOFF);
        when(db.queryForList(contains("FOR UPDATE"), eq(String.class), eq(kept.toString())))
                .thenReturn(List.of(kept.toString()));
        assertThat(service().removeOrphans(1000)).isZero();
        verify(guard).lock(kept);
        verifyNoInteractions(storage);
        create(CUTOFF);
        create(CUTOFF.minusSeconds(1));
        assertThat(service().removeOrphans(1)).isOne();
        verify(storage).delete(any());
    }

    @Test
    void failedStorageRemovalRemainsEligibleNextPass() throws Exception {
        var candidate = create(CUTOFF);
        doThrow(new IOException("temporary")).doNothing().when(storage).delete(candidate);
        var service = service();
        assertThat(service.removeOrphans(10)).isZero();
        assertThat(service.removeOrphans(10)).isOne();
        verify(guard, times(2)).lock(candidate);
    }

    private UUID create(Instant time) throws IOException {
        var id = UUID.randomUUID();
        Files.setLastModifiedTime(Files.createFile(root.resolve(id.toString())), FileTime.from(time));
        return id;
    }

    private AttachmentReconciliationService service() {
        return new AttachmentReconciliationService(root.toString(), db, storage, guard,
                Clock.fixed(NOW, ZoneOffset.UTC), mock(PlatformTransactionManager.class));
    }
}
