package com.aether.loop;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * Virtual threads for blocking IO, with an optional concurrency limit.
 */
public final class BackgroundIoExecutor implements Executor, AutoCloseable {

    private final ExecutorService executor;
    private final int threadCount;
    private final Semaphore permits;

    public BackgroundIoExecutor(String threadPrefix) {
        this(threadPrefix, defaultThreadCount());
    }

    public BackgroundIoExecutor(String threadPrefix, int threads) {
        Objects.requireNonNull(threadPrefix, "threadPrefix");
        this.threadCount = Math.max(1, threads);
        this.permits = new Semaphore(threadCount, false);
        if (this.threadCount == 1) {
            var platformFactory = Thread.ofPlatform().daemon(true).name(threadPrefix + "-", 1).factory();
            this.executor = Executors.newSingleThreadExecutor(platformFactory);
        } else {
            var virtualFactory = Thread.ofVirtual().name(threadPrefix + "-", 1).factory();
            this.executor = Executors.newThreadPerTaskExecutor(virtualFactory);
        }
    }

    public static int defaultThreadCount() {
        return Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    }

    public int threadCount() {
        return threadCount;
    }

    @Override
    public void execute(Runnable command) {
        Objects.requireNonNull(command, "command");
        if (threadCount == 1) {
            executor.execute(command);
            return;
        }
        executor.execute(() -> {
            try {
                permits.acquire();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                command.run();
            } finally {
                permits.release();
            }
        });
    }

    public CompletableFuture<Void> runAsync(Runnable task) {
        return CompletableFuture.runAsync(task, this);
    }

    public <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier) {
        return CompletableFuture.supplyAsync(supplier, this);
    }

    public void shutdownAndAwait(long timeoutMillis) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(Math.max(1L, timeoutMillis), TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    @Override
    public void close() {
        shutdownAndAwait(3000L);
    }
}
