package com.aether.runtime.loop;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Pool of phased single-writer {@link ShardedEventLoop} instances with least-loaded actor binding
 * and deterministic UUID-based shard routing.
 */
public final class ShardedEventLoopGroup implements AutoCloseable {

    private final ShardedEventLoop[] shards;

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

    public void startAll() {
        for (ShardedEventLoop shard : shards) {
            shard.start();
        }
    }

    public void shutdownAll(long joinTimeoutPerShardMillis) {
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

    public ShardedEventLoop primaryShard() {
        return shards[0];
    }

    public ShardedEventLoop shardFor(UUID id) {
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
}
