package com.aether.loop;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Pool of phased single-writer {@link ShardedEventLoop} shards (Netty 4.2 {@code SingleThreadEventExecutor}
 * + JCTools MPSC) with least-loaded actor binding, deterministic UUID routing, and aggregate stats.
 */
public final class ShardedEventLoopGroup implements AutoCloseable {

    private final ShardedEventLoop[] shards;

    public ShardedEventLoopGroup(
            String threadPrefix,
            int configuredWorkers,
            @Nullable IntSupplier frameEndHook,
            @Nullable Consumer<Throwable> errorHandler
    ) {
        Objects.requireNonNull(threadPrefix, "threadPrefix");
        int count = resolveWorkerCount(configuredWorkers);
        this.shards = new ShardedEventLoop[count];
        for (int i = 0; i < count; i++) {
            this.shards[i] = new ShardedEventLoop(i, count, threadPrefix + "-Shard-" + i, frameEndHook, errorHandler);
        }
    }

    public static int resolveWorkerCount(int configured) {
        return resolveWorkerCount(configured, Runtime.getRuntime().availableProcessors());
    }

    public static int resolveWorkerCount(int configured, int availableProcessors) {
        int cpus = Math.max(1, availableProcessors);
        int maxManual = Math.max(1, Math.min(8, cpus - 1));
        if (configured <= 0) {
            return Math.max(1, Math.min(4, Math.min(maxManual, cpus / 2)));
        }
        return Math.max(1, Math.min(maxManual, configured));
    }

    public void setFrameEndHook(@Nullable IntSupplier hook) {
        for (ShardedEventLoop shard : shards) {
            shard.setFrameEndHook(hook);
        }
    }

    /** Returns {@code true} when {@code loop} is one of this group's shard workers. */
    public boolean owns(@Nullable ShardedEventLoop loop) {
        if (loop == null) return false;
        int index = loop.shardIndex();
        return index >= 0 && index < shards.length && shards[index] == loop;
    }

    public ShardedEventLoop spatialShard(UUID playerId) {
        return shards[Math.floorMod(playerId.hashCode(), shards.length)];
    }

    public void startAll() {
        for (ShardedEventLoop shard : shards) {
            shard.start();
        }
    }

    public void shutdownAll(long joinTimeoutMillis) {
        for (ShardedEventLoop shard : shards) {
            shard.initiateShutdown();
        }
        long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(Math.max(1L, joinTimeoutMillis));
        for (ShardedEventLoop shard : shards) {
            long remainingMs = Math.max(1L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
            shard.awaitTerminationMillis(remainingMs);
        }
    }

    @Override
    public void close() {
        shutdownAll(2000L);
    }

    public ShardedEventLoop assignLeastLoaded() {
        ShardedEventLoop best = shards[0];
        int bestLoad = best.assignedLoad();
        for (int i = 1; i < shards.length; i++) {
            int load = shards[i].assignedLoad();
            if (load < bestLoad) {
                best = shards[i];
                bestLoad = load;
            }
        }
        best.incrementAssignedLoad();
        return best;
    }

    public ShardedEventLoop primaryShard() { return shards[0]; }
    public ShardedEventLoop shardAt(int index) { return shards[index]; }
    public int shardCount() { return shards.length; }
    public List<ShardedEventLoop> shards() { return Arrays.asList(shards); }

    public int totalActiveCount() {
        int sum = 0;
        for (ShardedEventLoop shard : shards) sum += shard.activeCount();
        return sum;
    }

    public int totalPendingCommands() {
        int total = 0;
        for (ShardedEventLoop shard : shards) total += shard.pendingCommands();
        return total;
    }

    public long maxLastTickDurationNanos() {
        long max = 0L;
        for (ShardedEventLoop shard : shards) max = Math.max(max, shard.lastTickDurationNanos());
        return max;
    }

    public int totalLastFlushedCount() {
        int total = 0;
        for (ShardedEventLoop shard : shards) total += shard.lastFlushedCount();
        return total;
    }

    public List<ShardStats> shardStats() {
        List<ShardStats> stats = new ArrayList<>(shards.length);
        for (ShardedEventLoop shard : shards) {
            stats.add(new ShardStats(
                    shard.shardIndex(),
                    shard.name(),
                    shard.activeCount(),
                    shard.pendingCommands(),
                    shard.lastTickDurationNanos() / 1_000L,
                    shard.lastFlushedCount()
            ));
        }
        return List.copyOf(stats);
    }

    public record ShardStats(
            int index,
            String name,
            int activeCount,
            int pendingCommands,
            long lastTickMicros,
            int lastFlushedCount
    ) {
    }
}
