package com.aether.loop;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Pool of phased single-writer {@link ShardedEventLoop} instances with least-loaded actor binding,
 * optional sticky owner affinity, deterministic UUID shard routing, and aggregate diagnostics.
 */
public final class ShardedEventLoopGroup implements AutoCloseable {

    private final ShardedEventLoop[] shards;
    private final ConcurrentHashMap<UUID, ShardedEventLoop> shardBindings = new ConcurrentHashMap<>();

    public ShardedEventLoopGroup(
            String threadPrefix,
            int configuredWorkers,
            @Nullable FrameFlusher frameFlusher,
            @Nullable Consumer<Throwable> errorHandler
    ) {
        Objects.requireNonNull(threadPrefix, "threadPrefix");
        int count = resolveWorkerCount(configuredWorkers);
        this.shards = new ShardedEventLoop[count];
        for (int i = 0; i < count; i++) {
            this.shards[i] = new ShardedEventLoop(i, count, threadPrefix + "-Shard-" + i, frameFlusher, errorHandler);
        }
    }

    public static int resolveWorkerCount(int configured) {
        return resolveWorkerCount(configured, Runtime.getRuntime().availableProcessors());
    }

    public static int resolveWorkerCount(int configured, int availableProcessors) {
        int cpus = Math.max(1, availableProcessors);
        int maxManual = Math.max(1, Math.min(8, cpus - 1));
        if (configured <= 0) {
            int auto = cpus / 2;
            return Math.max(1, Math.min(4, Math.min(maxManual, auto)));
        }
        return Math.max(1, Math.min(maxManual, configured));
    }

    public void setFrameFlusher(FrameFlusher flusher) {
        for (ShardedEventLoop shard : shards) shard.setFrameFlusher(flusher);
    }

    public ShardedEventLoop spatialShard(UUID playerId) {
        return shards[Math.floorMod(playerId.hashCode(), shards.length)];
    }

    public void startAll() {
        for (ShardedEventLoop shard : shards) {
            shard.start();
        }
    }

    public void shutdownAll(long joinTimeoutPerShardMillis) {
        shardBindings.clear();
        for (ShardedEventLoop shard : shards) {
            shard.shutdown(joinTimeoutPerShardMillis);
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

    public ShardedEventLoop assignShard(UUID ownerId) {
        ShardedEventLoop existing = shardBindings.get(ownerId);
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            ShardedEventLoop rechecked = shardBindings.get(ownerId);
            if (rechecked != null) {
                return rechecked;
            }
            ShardedEventLoop chosen = selectLeastLoadedFromHash(ownerId);
            chosen.incrementAssignedLoad();
            shardBindings.put(ownerId, chosen);
            return chosen;
        }
    }

    public void releaseShard(UUID ownerId) {
        ShardedEventLoop removed = shardBindings.remove(ownerId);
        if (removed != null) {
            removed.decrementAssignedLoad();
        }
    }

    public ShardedEventLoop primaryShard() {
        return shards[0];
    }

    public ShardedEventLoop shardAt(int index) {
        return shards[index];
    }

    public ShardedEventLoop shardFor(UUID id) {
        ShardedEventLoop bound = shardBindings.get(id);
        if (bound != null) {
            return bound;
        }
        if (shards.length == 1) {
            return shards[0];
        }
        int idx = Math.floorMod(id.hashCode(), shards.length);
        return shards[idx];
    }

    public int shardCount() {
        return shards.length;
    }

    public List<ShardedEventLoop> shards() {
        return Arrays.asList(shards);
    }

    public int totalActiveCount() {
        int sum = 0;
        for (ShardedEventLoop shard : shards) {
            sum += shard.activeCount();
        }
        return sum;
    }

    public int totalPendingCommands() {
        int total = 0;
        for (ShardedEventLoop shard : shards) {
            total += shard.pendingCommands();
        }
        return total;
    }

    public long maxLastTickDurationNanos() {
        long max = 0L;
        for (ShardedEventLoop shard : shards) {
            max = Math.max(max, shard.lastTickDurationNanos());
        }
        return max;
    }

    public int totalLastFlushedCount() {
        int total = 0;
        for (ShardedEventLoop shard : shards) {
            total += shard.lastFlushedCount();
        }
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

    private ShardedEventLoop selectLeastLoadedFromHash(UUID ownerId) {
        if (shards.length == 1) {
            return shards[0];
        }
        int startIndex = Math.floorMod(ownerId.hashCode(), shards.length);
        ShardedEventLoop best = shards[startIndex];
        int bestLoad = best.assignedLoad();
        for (int offset = 1; offset < shards.length; offset++) {
            ShardedEventLoop candidate = shards[(startIndex + offset) % shards.length];
            int load = candidate.assignedLoad();
            if (load < bestLoad) {
                best = candidate;
                bestLoad = load;
            }
        }
        return best;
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
