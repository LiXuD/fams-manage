package com.fams.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

/** Owned loopback listener for testing a real process boundary during approval. */
final class ReturnLossTestServer implements AutoCloseable {
    private final Path directory = Files.createTempDirectory("fams-return-loss-");
    private final Path marker = directory.resolve("ready");
    private Process process;

    ReturnLossTestServer() throws IOException {}

    int start() throws IOException, InterruptedException {
        Path log = directory.resolve("server.log");
        process = new ProcessBuilder("rtk", "proxy", System.getProperty("java.home") + "/bin/java",
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                ReturnLossTestServer.class.getName(), marker.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (!Files.exists(marker)) {
            if (!process.isAlive() || System.nanoTime() >= deadline) {
                throw new IOException("Return-loss listener did not become ready, exit="
                        + (process.isAlive() ? "timeout" : process.exitValue()));
            }
            Thread.sleep(50);
        }
        return Integer.parseInt(Files.readString(marker));
    }

    @Override
    public void close() throws IOException, InterruptedException {
        if (process != null) {
            var children = process.descendants().toList();
            children.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            for (var child : children) {
                assertFalse(child.onExit().orTimeout(10, TimeUnit.SECONDS).join().isAlive());
            }
        }
        Files.deleteIfExists(marker);
        Files.deleteIfExists(directory.resolve("starting"));
        Files.deleteIfExists(directory.resolve("server.log"));
        Files.delete(directory);
    }

    public static void main(String[] args) throws IOException {
        var settings = AuthHttpTest.DatabaseSettings.fromEnvironment(System.getenv());
        var application = new SpringApplication(
                HandoverHttpTest.TestApplication.class, HandoverHttpTest.MiniConfiguration.class);
        var context = application.run("--spring.profiles.active=fams-product",
                "--server.address=127.0.0.1", "--server.port=0",
                "--spring.datasource.url=" + settings.url(),
                "--spring.datasource.username=" + settings.username(),
                "--spring.datasource.password=" + settings.password(),
                "--spring.flyway.locations=classpath:db/migration/d6_04",
                "--fams.security.idempotency-hmac-key=test-idempotency-hmac-key-0123456789abcdef",
                "--fams.security.employee-phone-key=test-phone-key-0123456789abcdef-extra");
        int port = ((WebServerApplicationContext) context).getWebServer().getPort();
        Path marker = Path.of(args[0]);
        Path temporary = marker.resolveSibling("starting");
        Files.writeString(temporary, Integer.toString(port));
        Files.move(temporary, marker, StandardCopyOption.ATOMIC_MOVE);
    }
}
