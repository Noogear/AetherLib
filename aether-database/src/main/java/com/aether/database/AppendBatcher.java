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
 * High-throughput append batcher coalescing frequent log/ledger writes into bounded batch transactions
 * with a single shared {@link CompletableFuture} per pending batch bucket (zero per-item future alloc).
 */
public final class AppendBatcher<T> implements AutoCloseable {
    private static final ScheduledExecutorService TIMER =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("AetherDB-append").factory());

    private static final class Bucket<T> {
        final ArrayList<T> values;
        @Nullable CompletableFuture<Void> committed;

        Bucket(int initialCap) {
            this.values = new ArrayList<>(initialCap);
        }

        CompletableFuture<Void> future() {
            if (committed == null) committed = new CompletableFuture<>();
            return committed;
        }
    }

    private final ArrayDeque<Bucket<T>> queue = new ArrayDeque<>();
    private final int capacity;
    private final long delayMillis;
    private final Function<List<T>, CompletableFuture<Void>> write;
    private final int maxRetries;
    private final long retryDelayMillis;
    private final @Nullable BiConsumer<List<T>, Throwable> deadLetterHandler;
    private final AtomicLong flushedBatches = new AtomicLong();
    private final AtomicLong deadLetterBatches = new AtomicLong();
    private int pendingItems;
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

    public long deadLetterBatchCount() { return deadLetterBatches.get(); }
    public synchronized int pendingCount() { return pendingItems; }
    public long flushedBatchCount() { return flushedBatches.get(); }

    private Bucket<T> tailForAdd() {
        Bucket<T> tail = queue.peekLast();
        if (tail == null || tail.values.size() >= capacity) {
            tail = new Bucket<>(Math.min(capacity, 16));
            queue.addLast(tail);
        }
        return tail;
    }

    /** Zero-future fire-and-forget enqueue for bursty log streams. */
    public synchronized boolean offer(T value) {
        Objects.requireNonNull(value, "value");
        if (closed) return false;
        tailForAdd().values.add(value);
        pendingItems++;
        schedule();
        return true;
    }

    public synchronized CompletableFuture<Void> append(T value) {
        Objects.requireNonNull(value, "value");
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Append batcher has closed"));
        Bucket<T> tail = tailForAdd();
        tail.values.add(value);
        pendingItems++;
        CompletableFuture<Void> future = tail.future();
        schedule();
        return future;
    }

    public synchronized CompletableFuture<Void> appendAll(Collection<T> values) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Append batcher has closed"));
        if (values.isEmpty()) return CompletableFuture.completedFuture(null);
        var batch = List.copyOf(values);
        CompletableFuture<Void> single = null;
        List<CompletableFuture<Void>> multi = null;
        for (T value : batch) {
            Bucket<T> tail = tailForAdd();
            tail.values.add(value);
            pendingItems++;
            CompletableFuture<Void> f = tail.future();
            if (single == null) {
                single = f;
            } else if (single != f) {
                if (multi == null) {
                    multi = new ArrayList<>(4);
                    multi.add(single);
                }
                if (multi.getLast() != f) multi.add(f);
            }
        }
        schedule();
        return multi == null ? single : CompletableFuture.allOf(multi.toArray(CompletableFuture[]::new));
    }

    public synchronized CompletableFuture<Void> flushAll() {
        if (!writing && pendingItems == 0) return CompletableFuture.completedFuture(null);
        if (drain == null) drain = new CompletableFuture<>();
        schedule();
        return drain;
    }

    private void schedule() {
        if (pendingItems == 0 || writing) return;
        boolean immediate = drain != null || pendingItems >= capacity;
        if (timer != null && !immediate) return;
        if (timer != null) timer.cancel(false);
        timer = TIMER.schedule(this::flush, immediate ? 0 : delayMillis, TimeUnit.MILLISECONDS);
    }

    private void flush() {
        Bucket<T> bucket;
        synchronized (this) {
            timer = null;
            if (writing || queue.isEmpty()) return;
            writing = true;
            bucket = queue.removeFirst();
            pendingItems -= bucket.values.size();
        }
        flushedBatches.incrementAndGet();
        attemptWrite(bucket, 0);
    }

    private void attemptWrite(Bucket<T> bucket, int attempt) {
        try {
            write.apply(bucket.values).whenComplete((_, failure) -> handleWriteResult(bucket, attempt, failure));
        } catch (RuntimeException ex) {
            handleWriteResult(bucket, attempt, ex);
        }
    }

    private void handleWriteResult(Bucket<T> bucket, int attempt, Throwable failure) {
        if (failure != null && attempt < maxRetries) {
            long backoff = retryDelayMillis * (1L << Math.min(attempt, 6));
            TIMER.schedule(() -> attemptWrite(bucket, attempt + 1), backoff, TimeUnit.MILLISECONDS);
            return;
        }
        if (failure != null && deadLetterHandler != null) {
            deadLetterBatches.incrementAndGet();
            try {
                deadLetterHandler.accept(List.copyOf(bucket.values), failure);
            } catch (Throwable ignored) {}
        }
        CompletableFuture<Void> drained = null;
        Throwable finalFailure = null;
        synchronized (this) {
            writing = false;
            if (drain != null && drainFailure == null) drainFailure = failure;
            if (drain != null && pendingItems == 0) {
                drained = drain;
                finalFailure = drainFailure;
                drain = null;
                drainFailure = null;
            }
            schedule();
        }
        if (bucket.committed != null) finish(bucket.committed, failure);
        if (drained != null) finish(drained, finalFailure);
    }

    private static void finish(CompletableFuture<Void> target, Throwable failure) {
        if (failure == null) target.complete(null);
        else target.completeExceptionally(failure);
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
}
