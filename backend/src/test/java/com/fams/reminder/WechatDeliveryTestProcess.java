package com.fams.reminder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.SpringApplication;

/** Isolated development sender. The first JVM stops after recording acceptance but before returning it. */
final class WechatDeliveryTestProcess {
    private WechatDeliveryTestProcess() {}

    static void run(Path directory, boolean interrupt) throws IOException, InterruptedException {
        var builder = new ProcessBuilder("rtk", "proxy", System.getProperty("java.home") + "/bin/java",
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                WechatDeliveryTestProcess.class.getName(), directory.toString(), Boolean.toString(interrupt));
        var env = builder.environment();
        for (String key : new String[] {"URL", "USERNAME", "PASSWORD"}) {
            env.put("SPRING_DATASOURCE_" + key, env.get("D6_05_TEST_DATASOURCE_" + key));
        }
        var process = builder.redirectErrorStream(true).redirectOutput(directory.resolve("worker.log").toFile()).start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(100);
            while (process.isAlive() && System.nanoTime() < deadline) {
                if (interrupt && Files.exists(directory.resolve("received"))) {
                    return;
                }
                Thread.sleep(100);
            }
            if (interrupt || process.isAlive() || process.exitValue() != 0) {
                throw new IOException("WeChat test worker did not reach the expected delivery state");
            }
        } finally {
            if (process.isAlive()) {
                var children = process.descendants().toList();
                children.forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    throw new IOException("Test worker is still running");
                }
                for (var child : children) {
                    child.onExit().orTimeout(10, TimeUnit.SECONDS).join();
                }
            }
        }
    }

    public static void main(String[] args) {
        Path directory = Path.of(args[0]);
        boolean interrupt = Boolean.parseBoolean(args[1]);
        var application = new SpringApplication(WechatSubscriptionHttpRuntimeCase.TestApplication.class,
                WechatSubscriptionHttpRuntimeCase.StubWechatIdentity.class);
        try (var context = application.run("--spring.profiles.active=fams-product",
                "--server.address=127.0.0.1", "--server.port=0",
                "--spring.flyway.locations=classpath:db/migration/d6_04",
                "--fams.security.idempotency-hmac-key=test-idempotency-hmac-key-0123456789abcdef",
                "--fams.security.employee-phone-key=test-phone-key-0123456789abcdef-extra")) {
            WechatSubscriptionPort sender = delivery -> {
                try {
                    String key = delivery.deliveryKey();
                    Files.writeString(directory.resolve("calls"), key + System.lineSeparator(),
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    if (interrupt) {
                        var temporary = Files.writeString(directory.resolve("receiving"), key, StandardOpenOption.CREATE_NEW);
                        Files.move(temporary, directory.resolve("received"), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                        Thread.sleep(TimeUnit.MINUTES.toMillis(2));
                        throw new IllegalStateException("Expected parent to interrupt the worker");
                    }
                    return key.equals(Files.readString(directory.resolve("received")))
                            ? WechatSubscriptionPort.Result.ACCEPTED : WechatSubscriptionPort.Result.REJECTED;
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            };
            context.getBeanFactory().registerSingleton("ownedWechatSender", sender);
            context.getBean(NotificationDeliveryWorker.class).poll();
        }
    }
}
