package com.fams.attachment;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** INSTREAM sends bytes to a configured private clamd endpoint, never a user-supplied server path. */
public final class ClamdScanner implements MalwareScanner, AutoCloseable {
    private static final System.Logger LOG = System.getLogger(ClamdScanner.class.getName());
    private static final int MAX_TIMEOUT_MILLIS = 60_000;
    private static final int CHUNK_BYTES = 8192;
    private static final int MAX_REPLY_BYTES = 4096;
    private final InetSocketAddress endpoint;
    private final int timeoutMillis;
    private final ScheduledThreadPoolExecutor watchdog;

    public ClamdScanner(String host, int port, int timeoutMillis) {
        if (timeoutMillis <= 0 || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("Scan timeout must be within 1..60000 milliseconds");
        }
        endpoint = new InetSocketAddress(host, port);
        this.timeoutMillis = timeoutMillis;
        // 阿里规约 01-(七)2/4：每个扫描器共享一个定时线程，只保留正在扫描的连接的截止任务。
        watchdog = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon().name("fams-clamd-deadline-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
        watchdog.setRemoveOnCancelPolicy(true);
    }

    @Override
    public Result scan(InputStream content) {
        try (Socket socket = new Socket()) {
            // SO_TIMEOUT alone cannot interrupt an upload blocked on a daemon that stopped reading.
            var deadline = watchdog.schedule(() -> expire(socket), timeoutMillis, TimeUnit.MILLISECONDS);
            try {
                socket.connect(endpoint, timeoutMillis);
                socket.setSoTimeout(timeoutMillis);
                try (var output = new DataOutputStream(socket.getOutputStream());
                        var input = socket.getInputStream()) {
                    if (!sendContent(content, output)) {
                        return Result.UNAVAILABLE;
                    }
                    return readReply(input);
                }
            } finally {
                deadline.cancel(false);
            }
        } catch (IOException | RejectedExecutionException unavailable) {
            return Result.UNAVAILABLE;
        }
    }

    private static boolean sendContent(InputStream content, DataOutputStream output) throws IOException {
        output.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
        byte[] buffer = new byte[CHUNK_BYTES];
        long total = 0;
        int read;
        while ((read = content.read(buffer)) != -1) {
            total += read;
            if (total > LocalAttachmentStorage.MAX_FILE_BYTES) {
                return false;
            }
            output.writeInt(read);
            output.write(buffer, 0, read);
        }
        output.writeInt(0);
        output.flush();
        return true;
    }

    private static Result readReply(InputStream input) throws IOException {
        var response = new ByteArrayOutputStream();
        int next;
        while ((next = input.read()) != 0) {
            if (next < 0 || response.size() >= MAX_REPLY_BYTES) {
                return Result.UNAVAILABLE;
            }
            response.write(next);
        }
        String result = response.toString(StandardCharsets.UTF_8);
        if ("stream: OK".equals(result)) {
            return Result.CLEAN;
        }
        return result.startsWith("stream: ") && result.endsWith(" FOUND")
                ? Result.INFECTED : Result.UNAVAILABLE;
    }

    private static void expire(Socket socket) {
        try {
            socket.close();
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not close timed-out clamd connection", failure);
        }
    }

    @Override
    public void close() {
        // Keep deadlines for scans already in progress during application shutdown.
        watchdog.shutdown();
    }
}
