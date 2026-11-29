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
 * draining lock-free MPSC commands, advancing an embedded O(1) {@link TickWheel}, parking cleanly
 * when idle, and invoking an optional {@link FrameFlusher} at the end of every active frame.
 *
 * <p>Unifies {@code WorkerShard} (AetherMinions) and {@code PetEventLoop} (AetherPets).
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
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(this::runLoop, name);
        thread.setDaemon(true);
        this.workerThread = thread;
        thread.start();
    }

    public void shutdown(long joinTimeoutMillis) {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        Thread thread = this.workerThread;
        if (thread != null) {
            LockSupport.unpark(thread);
            try {
                thread.join(Math.max(1L, joinTimeoutMillis));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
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

    public long lastTickDurationNanos() {
        return lastTickDurationNanos;
    }

    public int lastFlushedCount() {
        return lastFlushedCount;
    }

    public void execute(Runnable command) {
        if (command == null) {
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
        execute(() -> {
            if (tickables.remove(id) != null) {
                activeCount = tickables.size();
            }
        });
    }

    public void scheduleDelayed(Runnable task, long delayTicks) {
        execute(() -> tickWheel.schedule(task, delayTicks));
    }

    public TickWheel tickWheel() {
        if (!inEventLoop()) {
            throw new IllegalStateException("TickWheel may only be accessed from shard thread " + name);
        }
        return tickWheel;
    }

    private void wakeIfParked() {
        if (parked.get()) {
            Thread thread = this.workerThread;
            if (thread != null) {
                LockSupport.unpark(thread);
            }
        }
    }

    private void runLoop() {
        if (phaseOffsetNanos > 0L) {
            LockSupport.parkNanos(phaseOffsetNanos);
        }
        long nextTickNanos = System.nanoTime();
        while (running.get()) {
            drainCommands();

            if (tickables.isEmpty() && tickWheel.isEmpty() && pendingCommands.get() == 0) {
                parked.set(true);
                try {
                    if (running.get() && pendingCommands.get() == 0) {
                        LockSupport.park();
                    }
                } finally {
                    parked.set(false);
                }
                nextTickNanos = System.nanoTime();
                continue;
            }

            long now = System.nanoTime();
            long remaining = nextTickNanos - now;
            if (remaining > MIN_PARK_NANOS) {
                parked.set(true);
                try {
                    if (running.get() && pendingCommands.get() == 0) {
                        LockSupport.parkNanos(remaining);
                    }
                } finally {
                    parked.set(false);
                }
                continue;
            }

            long tickStart = System.nanoTime();
            runFrame();
            lastTickDurationNanos = System.nanoTime() - tickStart;

            nextTickNanos += TICK_NANOS;
            long after = System.nanoTime();
            if (after - nextTickNanos > TICK_NANOS * 4L) {
                nextTickNanos = after;
            }
        }

        // Final drain on shutdown
        drainCommands();
        tickables.clear();
        tickWheel.clear();
        activeCount = 0;
    }

    private void runFrame() {
        frameFlusher.beginFrame(frameBuffer);
        try {
            drainCommands();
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
        } finally {
            lastFlushedCount = frameFlusher.endFrame();
        }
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
}
