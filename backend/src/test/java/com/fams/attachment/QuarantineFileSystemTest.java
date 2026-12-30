package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QuarantineFileSystemTest {
    @Test
    void symbolicDirectoryIsRejectedBeforeWriting(@TempDir Path temp) throws IOException {
        var target = Files.createDirectory(temp.resolve("real"));
        var link = Files.createSymbolicLink(temp.resolve("link"), target);
        assertThatThrownBy(() -> new LocalAttachmentStorage(link))
                .isInstanceOf(IOException.class).hasMessage("Quarantine must not be a symbolic link");
        assertThat(target).isEmptyDirectory();
    }

    @Test
    void providerWithoutPosixAttributesCanStoreContent(@TempDir Path temp) throws IOException {
        try (var zip = FileSystems.newFileSystem(temp.resolve("store.zip"), Map.of("create", "true"))) {
            var root = zip.getPath("/quarantine");
            var storage = new LocalAttachmentStorage(root);
            assertThat(Files.getFileStore(root).supportsFileAttributeView("posix")).isFalse();
            byte[] bytes = {1, 2, 3};
            var stored = storage.quarantine(new ByteArrayInputStream(bytes));
            assertThat(stored.size()).isEqualTo(bytes.length);
            assertThat(Files.readAllBytes(root.resolve(stored.id().toString()))).containsExactly(bytes);
        }
    }
}
