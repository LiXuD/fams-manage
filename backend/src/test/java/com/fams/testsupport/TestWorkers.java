package com.fams.testsupport;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Per-test workers. Each fixture owns and closes its pool, even if an assertion fails. */
public final class TestWorkers {
    private TestWorkers() { }

    public static ThreadPoolExecutor fixed(int parallelism) {
        // 阿里规约 01-(七)2/4：有界队列，拒绝时直接失败，避免在测试主线程执行等待屏障的任务。
        return new ThreadPoolExecutor(parallelism, parallelism, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(parallelism),
                Thread.ofPlatform().name("fams-test-worker-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    public static ScheduledThreadPoolExecutor reminderScanner() {
        return new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().name("fams-test-reminder-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }
}
