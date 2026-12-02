package com.aether.runtime.loop;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
    private final FrameFlusher frameFlusher;
    private final Object frameBuffer;
    private final Consumer<Throwable> errorHandler;

    private final ConcurrentLinkedQueue<Runnable> commandQueue = new ConcurrentLinkedQueue<>();
    private final Map<UUID, Runnable> tickables = new LinkedHashMap<>();
    private final List<Runnable> tickBuffer = new ArrayList<>();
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

    public void registerTickable(UUID id, Runnable tickTask) {
        execute(() -> {
            tickables.put(id, tickTask);
            activeCount = tickables.size();
        });
    }

    public void unregisterTickable(UUID id) {
        unregisterTickable(id, null);
    }

    public void unregisterTickable(UUID id, @Nullable Runnable onUnregistered) {
        if (stopped.get() || !running.get()) {
            if (onUnregistered != null) {
                safeRun(onUnregistered);
            }
            return;
        }
        execute(() -> {
            tickables.remove(id);
            activeCount = tickables.size();
            if (onUnregistered != null) {
                safeRun(onUnregistered);
            }
        });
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

    private void runLoop() {
        long nextTickNanos = System.nanoTime() + TICK_NANOS + phaseOffsetNanos;
        while (running.get()) {
            boolean didTick = false;
            frameFlusher.beginFrame(frameBuffer);
            try {
                drainCommands();

                long now = System.nanoTime();
                if (now >= nextTickNanos) {
                    didTick = true;
                    long tickStart = now;
                    tickWheel.advanceOneTick(errorHandler);
                    if (!tickables.isEmpty()) {
                        tickBuffer.clear();
                        tickBuffer.addAll(tickables.values());
                        for (int i = 0, size = tickBuffer.size(); i < size; i++) {
                            safeRun(tickBuffer.get(i));
                        }
                        tickBuffer.clear();
                    }
                    drainCommands();
                    lastTickDurationNanos = System.nanoTime() - tickStart;
                    nextTickNanos += TICK_NANOS;
                    if (nextTickNanos < now - TICK_NANOS) {
                        nextTickNanos = now + TICK_NANOS;
                    }
                }
            } finally {
                int flushed = frameFlusher.endFrame();
                if (didTick || flushed > 0) {
                    lastFlushedCount = flushed;
                }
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
                    frameFlusher.beginFrame(frameBuffer);
                    try {
                        tickWheel.advanceBy(elapsedTicks, errorHandler);
                    } finally {
                        int flushed = frameFlusher.endFrame();
                        if (flushed > 0) {
                            lastFlushedCount = flushed;
                        }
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

        frameFlusher.beginFrame(frameBuffer);
        try {
            drainCommands();
        } finally {
            frameFlusher.endFrame();
        }
        tickables.clear();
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
