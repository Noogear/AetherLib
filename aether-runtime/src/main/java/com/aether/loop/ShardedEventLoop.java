package com.aether.loop;

import io.netty.util.concurrent.FastThreadLocalThread;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import io.netty.util.internal.PlatformDependent;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Delayed;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Single-writer asynchronous shard event loop backed by Netty 4.2 {@link SingleThreadEventExecutor}
 * with JCTools lock-free {@code MpscUnboundedArrayQueue}, {@link FastThreadLocalThread}, lazy
 * single-timer 50ms phased simulation ticks (zero wakeups while idle), and per-batch frame flushing.
 */
public final class ShardedEventLoop extends SingleThreadEventExecutor {

    public static final long TICK_NANOS = 50_000_000L;
    public static final long TICK_MILLIS = 50L;

    /** Dedicated shard worker thread carrying a back-reference to its owning {@link ShardedEventLoop}. */
    public static final class ShardThread extends FastThreadLocalThread {
        private volatile @Nullable ShardedEventLoop owner;

        ShardThread(Runnable target, String name) {
            super(target, name);
            setDaemon(true);
        }

        public @Nullable ShardedEventLoop owner() {
            return owner;
        }

        void owner(ShardedEventLoop owner) {
            this.owner = owner;
        }
    }
    private static final Runnable[] EMPTY_TASKS = new Runnable[0];
    private static final ScheduledFuture<?> NOOP_FUTURE = new ScheduledFuture<>() {
        @Override public long getDelay(TimeUnit unit) { return 0L; }
        @Override public int compareTo(Delayed other) { return Long.compare(0L, other.getDelay(TimeUnit.NANOSECONDS)); }
        @Override public boolean cancel(boolean mayInterruptIfRunning) { return false; }
        @Override public boolean isCancelled() { return true; }
        @Override public boolean isDone() { return true; }
        @Override public @Nullable Object get() { return null; }
        @Override public @Nullable Object get(long timeout, TimeUnit unit) { return null; }
    };

    private final int shardIndex;
    private final long phaseOffsetNanos;
    private final String name;
    private final Consumer<Throwable> errorHandler;
    private volatile @Nullable IntSupplier frameEndHook;

    private final Map<UUID, Registration> registrations = new LinkedHashMap<>();
    private final Map<UUID, Runnable> tickables = new LinkedHashMap<>();
    private Runnable[] activeSnapshot = EMPTY_TASKS;
    private boolean snapshotDirty;
    private @Nullable ScheduledFuture<?> tickDriver;

    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean parked = new AtomicBoolean();
    private final AtomicInteger assignedLoad = new AtomicInteger();

    private volatile @Nullable Thread workerThread;
    private volatile long lastTickDurationNanos;
    private volatile int activeCount;
    private volatile int lastFlushedCount;

    public ShardedEventLoop(
            int shardIndex,
            int totalShards,
            String name,
            @Nullable IntSupplier frameEndHook,
            @Nullable Consumer<Throwable> errorHandler
    ) {
        super(null, fastThreadFactory(name), false);
        this.shardIndex = Math.max(0, shardIndex);
        int normalized = Math.max(1, totalShards);
        this.phaseOffsetNanos = normalized > 1 ? (TICK_NANOS * this.shardIndex) / normalized : 0L;
        this.name = Objects.requireNonNull(name, "name");
        this.frameEndHook = frameEndHook;
        this.errorHandler = errorHandler != null ? errorHandler : Throwable::printStackTrace;
    }

    private static ThreadFactory fastThreadFactory(String threadName) {
        return task -> new ShardThread(task, threadName);
    }

    @Override
    protected Queue<Runnable> newTaskQueue(int maxPendingTasks) {
        return PlatformDependent.newMpscQueue();
    }

    @Override
    protected void wakeup(boolean inEventLoop) {
        if (!inEventLoop && parked.compareAndSet(true, false)) {
            Thread t = workerThread;
            if (t != null) {
                LockSupport.unpark(t);
            }
        }
    }

    @Override
    protected void run() {
        Thread current = Thread.currentThread();
        if (current instanceof ShardThread shardThread) {
            shardThread.owner(this);
        }
        workerThread = current;
        running.set(true);
        try {
            for (;;) {
                runAllTasks();
                flushFrame();
                if (confirmShutdown()) {
                    break;
                }
                long nextDelay = nextScheduledTaskNano();
                if (hasTasks() || nextDelay == 0L) {
                    continue;
                }
                parked.set(true);
                try {
                    if (!hasTasks() && !isShuttingDown()) {
                        if (nextDelay < 0L) {
                            LockSupport.park();
                        } else {
                            LockSupport.parkNanos(nextDelay);
                        }
                    }
                } finally {
                    parked.set(false);
                }
            }
        } finally {
            cancelTickDriver();
            registrations.clear();
            tickables.clear();
            activeSnapshot = EMPTY_TASKS;
            snapshotDirty = false;
            activeCount = 0;
            flushFrame();
            running.set(false);
        }
    }

    public void start() {
        if (!isShuttingDown() && running.compareAndSet(false, true)) {
            execute(() -> {});
        }
    }

    public void shutdown(long joinTimeoutMillis) {
        running.set(false);
        if (!isShuttingDown()) {
            shutdownGracefully(0L, Math.max(0L, joinTimeoutMillis), TimeUnit.MILLISECONDS);
        }
        if (!inEventLoop() && joinTimeoutMillis > 0L) {
            terminationFuture().awaitUninterruptibly(joinTimeoutMillis, TimeUnit.MILLISECONDS);
        }
    }

    void initiateShutdown() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (inEventLoop()) {
            cancelTickDriver();
        } else {
            super.execute(this::cancelTickDriver);
        }
        shutdownGracefully(0L, 250L, TimeUnit.MILLISECONDS);
    }

    void awaitTerminationMillis(long timeoutMillis) {
        if (!inEventLoop() && timeoutMillis > 0L) {
            terminationFuture().awaitUninterruptibly(timeoutMillis, TimeUnit.MILLISECONDS);
        }
    }

    public boolean isRunning() {
        return running.get() && !isShuttingDown();
    }

    public int shardIndex() { return shardIndex; }
    public long phaseOffsetNanos() { return phaseOffsetNanos; }
    public String name() { return name; }
    public int assignedLoad() { return assignedLoad.get(); }
    public int incrementAssignedLoad() { return assignedLoad.incrementAndGet(); }
    public int decrementAssignedLoad() { return assignedLoad.updateAndGet(v -> Math.max(0, v - 1)); }
    public int activeCount() { return activeCount; }
    public int pendingCommands() { return pendingTasks(); }
    public long lastTickDurationNanos() { return lastTickDurationNanos; }
    public int lastFlushedCount() { return lastFlushedCount; }

    void setFrameEndHook(@Nullable IntSupplier hook) {
        this.frameEndHook = hook;
    }

    @Override
    public void execute(@Nullable Runnable command) {
        if (command == null || isShutdown()) {
            return;
        }
        try {
            super.execute(command);
        } catch (RejectedExecutionException ignored) {
        }
    }

    public void executeInline(@Nullable Runnable command) {
        if (command == null || isShutdown()) {
            return;
        }
        if (inEventLoop()) {
            safeRun(command);
        } else {
            execute(command);
        }
    }

    public ScheduledFuture<?> scheduleDelayed(@Nullable Runnable task, long delayTicks) {
        return scheduleDelayedMillis(task, Math.max(1L, delayTicks) * TICK_MILLIS);
    }

    public ScheduledFuture<?> scheduleDelayedMillis(@Nullable Runnable task, long delayMillis) {
        if (task == null || isShuttingDown()) {
            return NOOP_FUTURE;
        }
        try {
            return super.schedule(() -> safeRun(task), Math.max(1L, delayMillis), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignored) {
            return NOOP_FUTURE;
        }
    }

    public interface TickHandle {
        UUID id();
        boolean isPaused();
        boolean isCancelled();
        void pause();
        void resume();
        void cancel();
        void cancel(@Nullable Runnable onCancelled);
    }

    public TickHandle registerTickHandle(UUID id, Runnable tickTask) {
        return registerTickHandle(id, tickTask, false);
    }

    public TickHandle registerTickHandle(UUID id, Runnable tickTask, boolean startPaused) {
        Registration registration = new Registration(id, tickTask, startPaused);
        if (isShuttingDown()) {
            registration.cancelled = true;
            return registration;
        }
        executeInline(() -> {
            Registration previous = registrations.put(id, registration);
            if (previous != null) {
                previous.cancelled = true;
            }
            registration.updateActive();
        });
        return registration;
    }

    private void runTick() {
        long start = System.nanoTime();
        if (!tickables.isEmpty()) {
            if (snapshotDirty) {
                activeSnapshot = tickables.values().toArray(EMPTY_TASKS);
                snapshotDirty = false;
            }
            for (Runnable task : activeSnapshot) {
                safeRun(task);
            }
        }
        lastTickDurationNanos = System.nanoTime() - start;
    }

    private void syncTickDriver() {
        if (tickables.isEmpty()) {
            cancelTickDriver();
        } else if (tickDriver == null && !isShuttingDown()) {
            long initialDelay = phaseOffsetNanos > 0L ? phaseOffsetNanos : TICK_NANOS;
            tickDriver = super.scheduleAtFixedRate(this::runTick, initialDelay, TICK_NANOS, TimeUnit.NANOSECONDS);
        }
    }

    private void cancelTickDriver() {
        ScheduledFuture<?> current = this.tickDriver;
        if (current != null) {
            this.tickDriver = null;
            current.cancel(false);
        }
    }

    private void flushFrame() {
        IntSupplier hook = this.frameEndHook;
        if (hook != null) {
            try {
                int flushed = hook.getAsInt();
                if (flushed > 0) {
                    lastFlushedCount = flushed;
                }
            } catch (Throwable ex) {
                errorHandler.accept(ex);
            }
        }
    }

    private void safeRun(Runnable task) {
        try {
            task.run();
        } catch (Throwable ex) {
            errorHandler.accept(ex);
        }
    }

    private final class Registration implements TickHandle {
        private final UUID id;
        private final Runnable task;
        private volatile boolean paused;
        private volatile boolean cancelled;

        Registration(UUID id, Runnable task, boolean paused) {
            this.id = Objects.requireNonNull(id);
            this.task = Objects.requireNonNull(task);
            this.paused = paused;
        }

        @Override public UUID id() { return id; }
        @Override public boolean isPaused() { return paused; }
        @Override public boolean isCancelled() { return cancelled || isShuttingDown(); }
        @Override public void pause() { setPaused(true); }
        @Override public void resume() { setPaused(false); }
        @Override public void cancel() { cancel(null); }

        private void setPaused(boolean value) {
            executeInline(() -> {
                if (registrations.get(id) == this && paused != value) {
                    paused = value;
                    updateActive();
                }
            });
        }

        private void updateActive() {
            if (paused) {
                tickables.remove(id);
            } else {
                tickables.put(id, task);
            }
            snapshotDirty = true;
            activeCount = tickables.size();
            syncTickDriver();
        }

        @Override
        public void cancel(@Nullable Runnable onCancelled) {
            if (!isRunning()) {
                cancelled = true;
                if (onCancelled != null) safeRun(onCancelled);
                return;
            }
            executeInline(() -> {
                cancelled = true;
                if (registrations.remove(id, this)) {
                    tickables.remove(id);
                    snapshotDirty = true;
                    activeCount = tickables.size();
                    syncTickDriver();
                }
                if (onCancelled != null) safeRun(onCancelled);
            });
        }
    }
}
