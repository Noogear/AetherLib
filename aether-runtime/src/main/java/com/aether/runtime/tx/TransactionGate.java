package com.aether.runtime.tx;

import com.aether.loop.TickWheel;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

public final class TransactionGate implements AutoCloseable {
    private static final boolean TEST_HOOKS = Boolean.getBoolean("aether.testHooks");
    private static final long WHEEL_TICK_MS = 25L;

    private record Key(String gate, String resource) {}

    private static final class Counters {
        final LongAdder acquired = new LongAdder();
        final LongAdder rejected = new LongAdder();
        final LongAdder timedOut = new LongAdder();
        final LongAdder finished = new LongAdder();
        final LongAdder elapsedMs = new LongAdder();
        final LongAdder[] histogram = new LongAdder[16];

        Counters() {
            java.util.Arrays.setAll(histogram, ignored -> new LongAdder());
        }
    }

    public record Metrics(String gateId, long acquired, long busyRejected, long leaseTimeouts,
                          double averageMs, long p95Ms) {}

    private final ConcurrentHashMap<Key, Permit> permits = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Counters> counters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> delays = new ConcurrentHashMap<>();
    private final Object wheelLock = new Object();
    private final TickWheel watchdogWheel = new TickWheel();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile ScheduledExecutorService wheelDriver;

    private void ensureDriverStarted() {
        if (wheelDriver != null || closed.get()) {
            return;
        }
        synchronized (wheelLock) {
            if (wheelDriver != null || closed.get()) {
                return;
            }
            ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Aether-TxGate-TickWheel");
                t.setDaemon(true);
                return t;
            });
            exec.scheduleAtFixedRate(this::advanceWheel, WHEEL_TICK_MS, WHEEL_TICK_MS, TimeUnit.MILLISECONDS);
            wheelDriver = exec;
        }
    }

    private void advanceWheel() {
        if (closed.get()) {
            return;
        }
        synchronized (wheelLock) {
            if (!watchdogWheel.isEmpty()) {
                watchdogWheel.advanceOneTick(ignored -> {});
            }
        }
    }

    private TickWheel.TimerHandle scheduleOnWheel(Runnable task, long delayMs) {
        if (closed.get()) {
            return TickWheel.TimerHandle.NOOP;
        }
        ensureDriverStarted();
        long ticks = Math.max(1L, (delayMs + WHEEL_TICK_MS - 1L) / WHEEL_TICK_MS);
        synchronized (wheelLock) {
            return watchdogWheel.schedule(task, ticks);
        }
    }

    public final class Permit implements AutoCloseable {
        private final Key key;
        private final Counters counts;
        private final long acquiredAt = System.currentTimeMillis();
        private final long startNanos = System.nanoTime();
        private final long leaseNanos;
        private volatile TickWheel.TimerHandle watchdogHandle = TickWheel.TimerHandle.NOOP;
        private boolean settlementStarted;
        private boolean timeoutRecorded;

        private Permit(Key key, Counters counts, long leaseNanos) {
            this.key = key;
            this.counts = counts;
            this.leaseNanos = leaseNanos;
        }

        public String gateId() { return key.gate(); }
        public String resourceKey() { return key.resource(); }
        public long acquiredAtMs() { return acquiredAt; }

        public synchronized boolean active() {
            if (System.nanoTime() - startNanos >= leaseNanos) release(true);
            return permits.get(key) == this;
        }

        public synchronized boolean beginSettlement() {
            if (!active()) return false;
            settlementStarted = true;
            return true;
        }

        @Override public void close() { release(false); }

        private synchronized void release(boolean timeout) {
            if (timeout) {
                if (permits.get(key) != this || timeoutRecorded) return;
                timeoutRecorded = true;
                counts.timedOut.increment();
                if (settlementStarted) return;
            }
            watchdogHandle.cancel();
            if (!permits.remove(key, this)) return;
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            counts.elapsedMs.add(elapsed);
            counts.histogram[Math.min(15, 64 - Long.numberOfLeadingZeros(elapsed))].increment();
            counts.finished.increment();
        }
    }

    public Optional<Permit> tryAcquire(String gateId, String resourceKey, Duration lease) {
        Key key = new Key(gateId, resourceKey);
        Counters stats = counters.computeIfAbsent(gateId, ignored -> new Counters());
        long leaseNanos = Math.max(1L, lease.toNanos());
        long leaseMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(leaseNanos));
        Permit next = new Permit(key, stats, leaseNanos);
        for (;;) {
            Permit existing = permits.putIfAbsent(key, next);
            if (existing == null) {
                stats.acquired.increment();
                next.watchdogHandle = scheduleOnWheel(() -> next.release(true), leaseMs);
                return Optional.of(next);
            }
            if (existing.active()) {
                stats.rejected.increment();
                return Optional.empty();
            }
        }
    }

    public boolean active(String gateId, String resourceKey) {
        Permit current = permits.get(new Key(gateId, resourceKey));
        return current != null && current.active();
    }

    public <T> CompletableFuture<T> executeGuarded(String gateId, String resourceKey, Duration lease,
                                                   Supplier<CompletableFuture<T>> action, Supplier<T> onBusy) {
        var permit = tryAcquire(gateId, resourceKey, lease).orElse(null);
        if (permit == null) return CompletableFuture.completedFuture(onBusy.get());
        return testDelay(gateId).thenCompose(ignored -> permit.active() ? action.get()
                : CompletableFuture.completedFuture(onBusy.get())).whenComplete((result, error) -> permit.close());
    }

    public boolean setTestDelay(String gateId, long milliseconds) {
        if (!TEST_HOOKS || milliseconds < 0 || milliseconds > 10_000) return false;
        if (milliseconds == 0) delays.remove(gateId);
        else delays.put(gateId, milliseconds);
        return true;
    }

    public boolean isTestHooksEnabled() {
        return TEST_HOOKS;
    }

    public CompletableFuture<Void> testDelay(String gateId) {
        long delay = TEST_HOOKS ? delays.getOrDefault(gateId, 0L) : 0L;
        if (delay == 0L) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> future = new CompletableFuture<>();
        scheduleOnWheel(() -> future.complete(null), delay);
        return future;
    }

    public Metrics snapshot(String gateId) {
        Counters stats = counters.get(gateId);
        if (stats == null) return new Metrics(gateId, 0, 0, 0, 0, 0);
        long finished = stats.finished.sum();
        long target = Math.max(1, finished - finished / 20);
        long cumulative = 0;
        long p95 = 0;
        for (int i = 0; i < stats.histogram.length; i++) {
            cumulative += stats.histogram[i].sum();
            if (cumulative >= target) {
                p95 = (1L << i) - 1;
                break;
            }
        }
        return new Metrics(gateId, stats.acquired.sum(), stats.rejected.sum(), stats.timedOut.sum(),
                finished == 0 ? 0 : (double) stats.elapsedMs.sum() / finished, p95);
    }

    public java.util.Map<String, Metrics> snapshotAll() {
        java.util.Map<String, Metrics> out = new java.util.LinkedHashMap<>();
        for (String gateId : counters.keySet()) {
            out.put(gateId, snapshot(gateId));
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService exec = this.wheelDriver;
        this.wheelDriver = null;
        if (exec != null) {
            exec.shutdownNow();
        }
        synchronized (wheelLock) {
            watchdogWheel.clear();
        }
    }
}
