package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * High-throughput append batcher coalescing frequent log/ledger writes into bounded batch transactions,
 * with configurable transient retry backoff and dead-letter handling.
 */
public final class AppendBatcher<T> implements AutoCloseable {
    private static final ScheduledExecutorService TIMER =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("AetherDB-append").factory());

    private final ArrayDeque<Entry<T>> pending = new ArrayDeque<>();
    private final int capacity;
    private final long delayMillis;
    private final Function<List<T>, CompletableFuture<Void>> write;
    private final int maxRetries;
    private final long retryDelayMillis;
    private final @Nullable BiConsumer<List<T>, Throwable> deadLetterHandler;
    private final AtomicLong flushedBatches = new AtomicLong();
    private final AtomicLong deadLetterBatches = new AtomicLong();
    private ScheduledFuture<?> timer;
    private boolean writing;
    private boolean closed;
    private CompletableFuture<Void> drain;
    private Throwable drainFailure;

    public AppendBatcher(int capacity, Duration delay, Function<List<T>, CompletableFuture<Void>> write) {
        this(capacity, delay, write, 0, Duration.ofMillis(50), null);
    }

    public AppendBatcher(int capacity, Duration delay, Function<List<T>, CompletableFuture<Void>> write,
                         int maxRetries, Duration retryDelay,
                         @Nullable BiConsumer<List<T>, Throwable> deadLetterHandler) {
        this.capacity = capacity;
        this.delayMillis = delay.toMillis();
        this.write = Objects.requireNonNull(write);
        this.maxRetries = Math.max(0, maxRetries);
        this.retryDelayMillis = Math.max(1L, retryDelay != null ? retryDelay.toMillis() : 50L);
        this.deadLetterHandler = deadLetterHandler;
        if (capacity < 1 || delayMillis < 1) {
            throw new IllegalArgumentException("Batch capacity and delay must be positive");
        }
    }

    public long deadLetterBatchCount() {
        return deadLetterBatches.get();
    }

    /** Zero-future fire-and-forget enqueue for bursty log streams. */
    public synchronized boolean offer(T value) {
        Objects.requireNonNull(value, "value");
        if (closed) {
            return false;
        }
        pending.addLast(new Entry<>(value, null));
        schedule();
        return true;
    }

    public synchronized CompletableFuture<Void> append(T value) {
        Objects.requireNonNull(value, "value");
        if (closed) {
            return CompletableFuture.failedFuture(new IllegalStateException("Append batcher has closed"));
        }
        var committed = new CompletableFuture<Void>();
        pending.addLast(new Entry<>(value, committed));
        schedule();
        return committed;
    }

    public synchronized CompletableFuture<Void> appendAll(Collection<T> values) {
        if (closed) {
            return CompletableFuture.failedFuture(new IllegalStateException("Append batcher has closed"));
        }
        if (values.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        if (values.size() == 1) {
            return append(values.iterator().next());
        }
        var batch = List.copyOf(values);
        var futures = new CompletableFuture<?>[batch.size()];
        int index = 0;
        for (T value : batch) {
            var committed = new CompletableFuture<Void>();
            futures[index++] = committed;
            pending.addLast(new Entry<>(value, committed));
        }
        schedule();
        return CompletableFuture.allOf(futures);
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    public long flushedBatchCount() {
        return flushedBatches.get();
    }

    public synchronized CompletableFuture<Void> flushAll() {
        if (!writing && pending.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        if (drain == null) {
            drain = new CompletableFuture<>();
        }
        schedule();
        return drain;
    }

    private void schedule() {
        if (pending.isEmpty() || writing) {
            return;
        }
        boolean immediate = drain != null || pending.size() >= capacity;
        if (timer != null && !immediate) {
            return;
        }
        if (timer != null) {
            timer.cancel(false);
        }
        timer = TIMER.schedule(this::flush, immediate ? 0 : delayMillis, TimeUnit.MILLISECONDS);
    }

    private void flush() {
        List<Entry<T>> batch;
        List<T> values;
        synchronized (this) {
            timer = null;
            if (writing || pending.isEmpty()) {
                return;
            }
            writing = true;
            int size = Math.min(capacity, pending.size());
            batch = new ArrayList<>(size);
            values = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                Entry<T> entry = pending.removeFirst();
                batch.add(entry);
                values.add(entry.value());
            }
        }
        flushedBatches.incrementAndGet();
        attemptWrite(batch, values, 0);
    }

    private void attemptWrite(List<Entry<T>> batch, List<T> values, int attempt) {
        try {
            write.apply(values).whenComplete((ignored, failure) -> handleWriteResult(batch, values, attempt, failure));
        } catch (RuntimeException ex) {
            handleWriteResult(batch, values, attempt, ex);
        }
    }

    private void handleWriteResult(List<Entry<T>> batch, List<T> values, int attempt, Throwable failure) {
        if (failure != null && attempt < maxRetries) {
            long backoff = retryDelayMillis * (1L << Math.min(attempt, 6));
            TIMER.schedule(() -> attemptWrite(batch, values, attempt + 1), backoff, TimeUnit.MILLISECONDS);
            return;
        }
        if (failure != null && deadLetterHandler != null) {
            deadLetterBatches.incrementAndGet();
            try {
                deadLetterHandler.accept(List.copyOf(values), failure);
            } catch (Throwable ignored) {
            }
        }
        complete(batch, failure);
    }

    private void complete(List<Entry<T>> batch, Throwable failure) {
        CompletableFuture<Void> drained = null;
        Throwable finalFailure = null;
        synchronized (this) {
            writing = false;
            if (drain != null && drainFailure == null) {
                drainFailure = failure;
            }
            if (drain != null && pending.isEmpty()) {
                drained = drain;
                finalFailure = drainFailure;
                drain = null;
                drainFailure = null;
            }
            schedule();
        }
        for (Entry<T> entry : batch) {
            if (entry.committed() != null) {
                finish(entry.committed(), failure);
            }
        }
        if (drained != null) {
            finish(drained, finalFailure);
        }
    }

    private static void finish(CompletableFuture<Void> target, Throwable failure) {
        if (failure == null) {
            target.complete(null);
        } else {
            target.completeExceptionally(failure);
        }
    }

    @Override
    public void close() {
        CompletableFuture<Void> completion;
        synchronized (this) {
            closed = true;
            completion = flushAll();
        }
        completion.join();
    }

    private record Entry<T>(T value, @Nullable CompletableFuture<Void> committed) {}
}
