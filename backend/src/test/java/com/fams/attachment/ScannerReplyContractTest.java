package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class ScannerReplyContractTest {
    @Test
    void onlyCompleteRecognizedRepliesCanMarkAnObjectClean() throws IOException {
        assertThat(read("stream: OK\0")).isEqualTo(MalwareScanner.Result.CLEAN);
        assertThat(read("stream: sample FOUND\0")).isEqualTo(MalwareScanner.Result.INFECTED);
        for (String invalid : new String[] {"stream: OK", "stream: ERROR\0", "other FOUND\0", "x".repeat(4097) + "\0"}) {
            assertThat(read(invalid)).isEqualTo(MalwareScanner.Result.UNAVAILABLE);
        }
    }

    private MalwareScanner.Result read(String reply) throws IOException {
        try (var input = new ByteArrayInputStream(reply.getBytes(StandardCharsets.UTF_8))) {
            return ReflectionTestUtils.invokeMethod(ClamdScanner.class, "readReply", input);
        }
    }

    @Test
    void emptyScannerResultRemainsUnavailable() throws IOException {
        var id = UUID.randomUUID();
        var files = mock(AttachmentStorage.class);
        var scanner = mock(MalwareScanner.class);
        try (var input = InputStream.nullInputStream()) {
            when(files.quarantine(input)).thenReturn(new AttachmentStorage.StoredFile(id, 5, "sample"));
            when(files.open(id)).thenAnswer(call -> new ByteArrayInputStream("%PDF-".getBytes(StandardCharsets.US_ASCII)));
            var receipt = new AttachmentIntake(files, scanner).receive("sample.pdf", "application/pdf", input);
            assertThat(receipt.scanResult()).isEqualTo(MalwareScanner.Result.UNAVAILABLE);
        }
        assertThatThrownBy(() -> AttachmentFormat.validate("sample.pdf", "application/pdf", new byte[1], 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oversizedStreamIsRejectedByScannerAndLeavesNoPartialFile(@TempDir Path root) throws IOException {
        var storage = new LocalAttachmentStorage(root);
        byte[] data = new byte[(int) LocalAttachmentStorage.MAX_FILE_BYTES + 1];
        try (var input = new ByteArrayInputStream(data); var sink = new DataOutputStream(OutputStream.nullOutputStream())) {
            Boolean sent = ReflectionTestUtils.invokeMethod(ClamdScanner.class, "sendContent", input, sink);
            assertThat(sent).isFalse();
            input.reset();
            assertThatThrownBy(() -> storage.quarantine(input)).isInstanceOf(IOException.class)
                    .hasMessageContaining("20 MiB");
        }
        try (var files = Files.list(root)) {
            assertThat(files).isEmpty();
        }
    }
}
