package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class QuarantineRaceTest {
    @TempDir
    Path directory;

    @Test
    void objectRefreshedWhileWaitingForLockIsNoLongerAnOrphan() throws IOException {
        var path = Files.createFile(directory.resolve(UUID.randomUUID().toString()));
        var now = Instant.parse("2026-12-01T00:00:00Z");
        Files.setLastModifiedTime(path, FileTime.from(now.minusSeconds(90000)));
        var guard = mock(AttachmentObjectGuard.class);
        doAnswer(call -> {
            Files.setLastModifiedTime(path, FileTime.from(now));
            return null;
        }).when(guard).lock(any());
        var storage = mock(AttachmentStorage.class);
        var service = new AttachmentReconciliationService(directory.toString(), mock(JdbcTemplate.class),
                storage, guard, Clock.fixed(now, ZoneOffset.UTC), mock(PlatformTransactionManager.class));
        assertThat(service.removeOrphans(1)).isZero();
        assertThat(Files.getLastModifiedTime(path).toInstant()).isEqualTo(now);
        verifyNoInteractions(storage);
    }

    @Test
    void failedCreationDoesNotAttemptToRemoveAnExistingObject() throws IOException {
        var root = Files.createDirectory(directory.resolve("quarantine"));
        var store = new LocalAttachmentStorage(root);
        Files.move(root, directory.resolve("moved"));
        try (var bytes = new ByteArrayInputStream(new byte[] {1})) {
            assertThatThrownBy(() -> store.quarantine(bytes)).isInstanceOf(IOException.class);
        }
        assertThat(root).doesNotExist();
    }
}
