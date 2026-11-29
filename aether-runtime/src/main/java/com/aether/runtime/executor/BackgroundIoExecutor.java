package com.aether.runtime.executor;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Dedicated daemon IO thread pool for asynchronous SQLite/SQL operations, skin lookups,
 * HTTP requests, and async GUI page loading, isolated from simulation shards and Netty loops.
 */
public final class BackgroundIoExecutor implements Executor, AutoCloseable {

    private final ExecutorService executor;
    private final int threadCount;

    public BackgroundIoExecutor(String threadPrefix) {
        this(threadPrefix, defaultThreadCount());
    }

    public BackgroundIoExecutor(String threadPrefix, int threads) {
        Objects.requireNonNull(threadPrefix, "threadPrefix");
        this.threadCount = Math.max(1, threads);
        AtomicInteger ids = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(this.threadCount, runnable -> {
            Thread thread = new Thread(runnable, threadPrefix + "-" + ids.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    public static int defaultThreadCount() {
        return Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    }

    public int threadCount() {
        return threadCount;
    }

    @Override
    public void execute(Runnable command) {
        executor.execute(command);
    }

    public CompletableFuture<Void> runAsync(Runnable task) {
        return CompletableFuture.runAsync(task, executor);
    }

    public <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier) {
        return CompletableFuture.supplyAsync(supplier, executor);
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
