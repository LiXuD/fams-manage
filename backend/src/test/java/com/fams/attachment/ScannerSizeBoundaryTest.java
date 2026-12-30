package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;

import com.fams.testsupport.TestWorkers;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ScannerSizeBoundaryTest {
    @Test
    void oversizeStreamIsCutOffWithoutSendingEndMarker() throws Exception {
        try (var workers = TestWorkers.fixed(1);
                var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                var scanner = new ClamdScanner(server.getInetAddress().getHostAddress(), server.getLocalPort(), 10000)) {
            server.setSoTimeout(10000);
            var received = workers.submit(() -> readUntilDisconnect(server));
            var bytes = new byte[Math.toIntExact(LocalAttachmentStorage.MAX_FILE_BYTES + 1)];
            assertThat(scanner.scan(new ByteArrayInputStream(bytes))).isEqualTo(MalwareScanner.Result.UNAVAILABLE);
            assertThat(received.get(10, TimeUnit.SECONDS)).isEqualTo(LocalAttachmentStorage.MAX_FILE_BYTES);
        }
    }

    private long readUntilDisconnect(ServerSocket server) throws IOException {
        try (var socket = server.accept(); var input = new DataInputStream(socket.getInputStream())) {
            socket.setSoTimeout(10000);
            assertThat(input.readNBytes(10)).isEqualTo("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            long total = 0;
            while (true) {
                byte[] header = input.readNBytes(Integer.BYTES);
                if (header.length == 0) {
                    return total;
                }
                int length = java.nio.ByteBuffer.wrap(header).getInt();
                assertThat(length).isPositive();
                input.skipNBytes(length);
                total += length;
            }
        }
    }
}
