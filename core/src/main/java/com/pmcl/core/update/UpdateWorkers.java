package com.pmcl.core.update;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

/** 热更新核对和哈希用的短线程池。每个下标只写自己的结果，调用方在全部结束后再读。 */
final class UpdateWorkers {
    private static final int MAX_THREADS = 4;

    private UpdateWorkers() {}

    @FunctionalInterface
    interface IndexedTask {
        void run(int index) throws IOException;
    }

    static void parallel(int count, String threadName, IndexedTask task) throws IOException {
        if (count <= 0) return;
        if (count == 1) {
            task.run(0);
            return;
        }
        int threads = Math.min(MAX_THREADS, Math.min(count, Runtime.getRuntime().availableProcessors()));
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads), r -> {
            Thread t = new Thread(r, threadName);
            t.setDaemon(true);
            return t;
        });
        AtomicReference<IOException> failure = new AtomicReference<>();
        try {
            List<Future<?>> jobs = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int index = i;
                jobs.add(pool.submit(() -> {
                    if (failure.get() != null) return;
                    try {
                        task.run(index);
                    } catch (IOException e) {
                        failure.compareAndSet(null, e);
                    } catch (RuntimeException e) {
                        failure.compareAndSet(null, new IOException("热更新检查失败", e));
                    }
                }));
            }
            for (Future<?> job : jobs) {
                try {
                    job.get();
                } catch (InterruptedException e) {
                    pool.shutdownNow();
                    Thread.currentThread().interrupt();
                    throw new IOException("热更新检查已取消", e);
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    if (cause instanceof IOException io) throw io;
                    throw new IOException("热更新检查失败", cause);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        IOException error = failure.get();
        if (error != null) throw error;
    }
}
