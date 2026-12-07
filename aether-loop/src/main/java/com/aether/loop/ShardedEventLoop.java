package com.aether.loop;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Dedicated single-writer asynchronous shard event loop running a phased 50ms simulation tick,
 * draining lock-free MPSC commands, advancing an embedded O(1) {@link TickWheel} with idle
 * lookahead parking, and invoking an optional {@link FrameFlusher} at the end of every active frame.
 */
public final class ShardedEventLoop {

    public static final long TICK_NANOS = 50_000_000L;
    public static final long TICK_MILLIS = 50L;
    private static final long MIN_PARK_NANOS = 500_000L;

    private final int shardIndex;
    private final long phaseOffsetNanos;
    private final String name;
    private volatile FrameFlusher configuredFlusher;
    private FrameFlusher frameFlusher;
    private Object frameBuffer;
    private final Consumer<Throwable> errorHandler;

    private static final Runnable[] EMPTY_TASKS = new Runnable[0];

    private final ConcurrentLinkedQueue<Runnable> commandQueue = new ConcurrentLinkedQueue<>();
    private final Map<UUID, Registration> registrations = new LinkedHashMap<>();
    private final Map<UUID, Runnable> tickables = new LinkedHashMap<>();
    private Runnable[] activeSnapshot = EMPTY_TASKS;
    private boolean snapshotDirty = false;
    private final TickWheel tickWheel = new TickWheel();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private final AtomicBoolean parked = new AtomicBoolean(false);
    private final AtomicInteger pendingCommands = new AtomicInteger(0);
    private final AtomicInteger assignedLoad = new AtomicInteger(0);

    private volatile @Nullable Thread workerThread;
    private volatile long lastTickDurationNanos;
    private volatile int activeCount;
    private volatile int lastFlushedCount;

    public ShardedEventLoop(
            int shardIndex,
            int totalShards,
            String name,
            @Nullable FrameFlusher frameFlusher,
            @Nullable Consumer<Throwable> errorHandler
    ) {
        this.shardIndex = Math.max(0, shardIndex);
        int normalized = Math.max(1, totalShards);
        this.phaseOffsetNanos = normalized > 1 ? (TICK_NANOS * this.shardIndex) / normalized : 0L;
        this.name = name;
        this.frameFlusher = frameFlusher != null ? frameFlusher : FrameFlusher.NOOP;
        this.configuredFlusher = this.frameFlusher;
        this.frameBuffer = this.frameFlusher.createFrameBuffer();
        this.errorHandler = errorHandler != null ? errorHandler : Throwable::printStackTrace;
    }

    public void start() {
        if (stopped.get() || !running.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(this::runLoop, name);
        thread.setDaemon(true);
        this.workerThread = thread;
        thread.start();
    }

    public void shutdown(long joinTimeoutMillis) {
        stopped.set(true);
        if (!running.compareAndSet(true, false)) {
            return;
        }
        Thread thread = this.workerThread;
        if (thread != null) {
            parked.set(false);
            LockSupport.unpark(thread);
            if (Thread.currentThread() != thread && joinTimeoutMillis > 0L) {
                try {
                    thread.join(joinTimeoutMillis);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean inEventLoop() {
        return Thread.currentThread() == workerThread;
    }

    public int shardIndex() {
        return shardIndex;
    }

    public long phaseOffsetNanos() {
        return phaseOffsetNanos;
    }

    public String name() {
        return name;
    }

    public int assignedLoad() {
        return assignedLoad.get();
    }

    public int incrementAssignedLoad() {
        return assignedLoad.incrementAndGet();
    }

    public int decrementAssignedLoad() {
        return assignedLoad.updateAndGet(v -> Math.max(0, v - 1));
    }

    public int activeCount() {
        return activeCount;
    }

    public int pendingCommands() {
        return Math.max(0, pendingCommands.get());
    }

    public int scheduledTimerCount() {
        return tickWheel.size();
    }

    public long lastTickDurationNanos() {
        return lastTickDurationNanos;
    }

    public int lastFlushedCount() {
        return lastFlushedCount;
    }

    void setFrameFlusher(FrameFlusher flusher) {
        configuredFlusher = flusher;
    }

    private int runInFrame(Runnable work) {
        FrameFlusher configured = configuredFlusher;
        if (frameFlusher != configured) {
            frameFlusher = configured;
            frameBuffer = configured.createFrameBuffer();
        }
        return frameFlusher.runInFrame(frameBuffer, work);
    }

    public void execute(Runnable command) {
        if (command == null || stopped.get()) {
            return;
        }
        if (inEventLoop()) {
            safeRun(command);
            return;
        }
        commandQueue.offer(command);
        pendingCommands.incrementAndGet();
        wakeIfParked();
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
        execute(() -> {
            Registration previous = registrations.put(id, registration);
            if (previous != null) {
                previous.cancelled = true;
            }
            registration.updateActive();
        });
        return registration;
    }

    private final class Registration implements TickHandle {
        private final UUID id;
        private final Runnable task;
        private volatile boolean paused;
        private volatile boolean cancelled;

        Registration(UUID id, Runnable task, boolean paused) {
            this.id = java.util.Objects.requireNonNull(id);
            this.task = java.util.Objects.requireNonNull(task);
            this.paused = paused;
        }

        @Override public UUID id() { return id; }
        @Override public boolean isPaused() { return paused; }
        @Override public boolean isCancelled() { return cancelled || stopped.get(); }

        @Override public void pause() { setPaused(true); }
        @Override public void resume() { setPaused(false); }
        @Override public void cancel() { cancel(null); }

        private void setPaused(boolean value) {
            execute(() -> {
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
        }

        @Override
        public void cancel(@Nullable Runnable onCancelled) {
            if (stopped.get() || !running.get()) {
                cancelled = true;
                if (onCancelled != null) safeRun(onCancelled);
                return;
            }
            execute(() -> {
                remove();
                if (onCancelled != null) safeRun(onCancelled);
            });
        }

        private void remove() {
            cancelled = true;
            if (registrations.remove(id, this)) {
                tickables.remove(id);
                snapshotDirty = true;
                activeCount = tickables.size();
            }
        }
    }

    public TickWheel.TimerHandle scheduleDelayed(Runnable task, long delayTicks) {
        if (task == null || stopped.get()) {
            return TickWheel.TimerHandle.NOOP;
        }
        long clamped = Math.max(1L, delayTicks);
        if (inEventLoop()) {
            return tickWheel.schedule(task, clamped);
        }
        DeferredTimerHandle handle = new DeferredTimerHandle();
        execute(() -> {
            if (!handle.isCancelled()) {
                handle.bind(tickWheel.schedule(task, clamped));
            }
        });
        return handle;
    }

    public TickWheel.TimerHandle scheduleDelayedMillis(Runnable task, long delayMillis) {
        long delayTicks = Math.max(1L, (Math.max(1L, delayMillis) + TICK_MILLIS - 1L) / TICK_MILLIS);
        return scheduleDelayed(task, delayTicks);
    }

    public TickWheel tickWheel() {
        if (!inEventLoop()) {
            throw new IllegalStateException("TickWheel may only be accessed from shard thread " + name);
        }
        return tickWheel;
    }

    private void wakeIfParked() {
        if (parked.compareAndSet(true, false)) {
            Thread thread = this.workerThread;
            if (thread != null) {
                LockSupport.unpark(thread);
            }
        }
    }

    private boolean lastFrameTicked;
    private long lastFrameTickStart;

    private void tick() {
        long start = System.nanoTime();
        lastFrameTicked = true;
        lastFrameTickStart = start;
        tickWheel.advanceOneTick(errorHandler);
        if (!tickables.isEmpty()) {
            if (snapshotDirty) {
                activeSnapshot = tickables.values().toArray(EMPTY_TASKS);
                snapshotDirty = false;
            }
            for (Runnable task : activeSnapshot) {
                safeRun(task);
            }
        }
        drainCommands();
        lastTickDurationNanos = System.nanoTime() - start;
    }

    private void runLoop() {
        long nextTickNanos = System.nanoTime() + TICK_NANOS + phaseOffsetNanos;
        while (running.get()) {
            long deadline = nextTickNanos;
            int flushed = runInFrame(() -> {
                drainCommands();
                if (System.nanoTime() >= deadline) {
                    tick();
                }
            });
            if (lastFrameTicked || flushed > 0) {
                lastFlushedCount = flushed;
            }
            if (lastFrameTicked) {
                nextTickNanos += TICK_NANOS;
                if (nextTickNanos < lastFrameTickStart - TICK_NANOS) {
                    nextTickNanos = lastFrameTickStart + TICK_NANOS;
                }
                lastFrameTicked = false;
            }

            if (!commandQueue.isEmpty()) {
                continue;
            }

            if (tickables.isEmpty()) {
                long dueTicks = tickWheel.ticksUntilNextDue();
                if (dueTicks == Long.MAX_VALUE) {
                    parked.set(true);
                    try {
                        if (commandQueue.isEmpty() && running.get()) {
                            LockSupport.park();
                        }
                    } finally {
                        parked.set(false);
                    }
                    nextTickNanos = System.nanoTime() + TICK_NANOS + phaseOffsetNanos;
                    continue;
                }

                long parkStart = System.nanoTime();
                long waitNanos = dueTicks * TICK_NANOS;
                parked.set(true);
                try {
                    if (commandQueue.isEmpty() && running.get()) {
                        LockSupport.parkNanos(waitNanos);
                    }
                } finally {
                    parked.set(false);
                }
                long elapsedTicks = Math.max(0L, (System.nanoTime() - parkStart) / TICK_NANOS);
                if (elapsedTicks > 0L) {
                    int resumedFlush = runInFrame(() -> tickWheel.advanceBy(elapsedTicks, errorHandler));
                    if (resumedFlush > 0) {
                        lastFlushedCount = resumedFlush;
                    }
                }
                nextTickNanos = System.nanoTime() + TICK_NANOS + phaseOffsetNanos;
                continue;
            }

            long waitNanos = nextTickNanos - System.nanoTime();
            if (waitNanos > MIN_PARK_NANOS) {
                parked.set(true);
                try {
                    if (commandQueue.isEmpty() && running.get()) {
                        LockSupport.parkNanos(waitNanos);
                    }
                } finally {
                    parked.set(false);
                }
            }
        }

        runInFrame(this::drainCommands);
        registrations.clear();
        tickables.clear();
        activeSnapshot = EMPTY_TASKS;
        snapshotDirty = false;
        tickWheel.clear();
        activeCount = 0;
    }

    private void drainCommands() {
        Runnable cmd;
        while ((cmd = commandQueue.poll()) != null) {
            pendingCommands.decrementAndGet();
            safeRun(cmd);
        }
    }

    private void safeRun(Runnable task) {
        try {
            task.run();
        } catch (Throwable ex) {
            errorHandler.accept(ex);
        }
    }

    private static final class DeferredTimerHandle implements TickWheel.TimerHandle {
        private volatile boolean cancelled;
        private volatile @Nullable TickWheel.TimerHandle delegate;

        void bind(TickWheel.TimerHandle real) {
            this.delegate = real;
            if (cancelled) {
                real.cancel();
            }
        }

        @Override
        public void cancel() {
            this.cancelled = true;
            TickWheel.TimerHandle target = this.delegate;
            if (target != null) {
                target.cancel();
            }
        }

        @Override
        public boolean isCancelled() {
            TickWheel.TimerHandle target = this.delegate;
            return cancelled || (target != null && target.isCancelled());
        }

        @Override
        public boolean isDone() {
            TickWheel.TimerHandle target = this.delegate;
            return target != null && target.isDone();
        }
    }
}
