package com.fams.testsupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Runs a native page fixture while draining its output so a full pipe cannot block exit. */
public final class NativeProcess {
    private static final int CLEANUP_SECONDS = 10;

    private NativeProcess() { }

    public static String run(ProcessBuilder builder, int timeoutSeconds)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {
        try (var reader = TestWorkers.fixed(1)) {
            Process process = builder.redirectErrorStream(true).start();
            try {
                var output = reader.submit(() -> readOutput(process));
                assertTrue(process.waitFor(timeoutSeconds, TimeUnit.SECONDS),
                        () -> "Native page fixture timed out after " + timeoutSeconds + " seconds");
                String text = output.get(CLEANUP_SECONDS, TimeUnit.SECONDS);
                assertEquals(0, process.exitValue(), "Native page fixture failed");
                return text;
            } finally {
                if (process.isAlive()) {
                    try (var children = process.descendants()) {
                        children.forEach(ProcessHandle::destroyForcibly);
                    }
                    process.destroyForcibly();
                    assertTrue(process.waitFor(CLEANUP_SECONDS, TimeUnit.SECONDS), "Fixture did not terminate");
                }
            }
        }
    }

    private static String readOutput(Process process) throws IOException {
        // 阿里规约 02-(二)6：正常退出和异常中止均释放进程输出流。
        try (InputStream input = process.getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
