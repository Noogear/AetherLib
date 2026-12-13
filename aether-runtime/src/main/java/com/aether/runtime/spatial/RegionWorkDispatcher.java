package com.aether.runtime.spatial;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Budgeted chunk-scoped Folia/Paper region task dispatcher.
 */
public final class RegionWorkDispatcher implements AutoCloseable {

    private final Plugin plugin;
    private final LoadedChunkRegistry loadedChunks;
    private final ConcurrentHashMap<ChunkKey, ChunkQueue> chunkQueues = new ConcurrentHashMap<>();
    private final AtomicInteger maxActionsPerChunkDrain = new AtomicInteger(12);
    private final AtomicBoolean acceptingWork = new AtomicBoolean(true);

    public RegionWorkDispatcher(Plugin plugin, LoadedChunkRegistry loadedChunks, int maxActionsPerChunkDrain) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.loadedChunks = Objects.requireNonNull(loadedChunks, "loadedChunks");
        this.maxActionsPerChunkDrain.set(Math.max(1, maxActionsPerChunkDrain));
    }

    public void setMaxActionsPerChunkDrain(int budget) {
        maxActionsPerChunkDrain.set(Math.max(1, budget));
    }

    public int maxActionsPerChunkDrain() {
        return maxActionsPerChunkDrain.get();
    }

    public boolean submitChunkTask(BlockPos anchor, Runnable regionTask) {
        return submitChunkTask(anchor.chunkKey(), regionTask);
    }

    public boolean submitChunkTask(ChunkKey key, Runnable regionTask) {
        if (!acceptingWork.get() || regionTask == null || Bukkit.getServer() == null || !plugin.isEnabled()) {
            return false;
        }
        if (!loadedChunks.isLoaded(key)) {
            return false;
        }
        ChunkQueue[] toSchedule = new ChunkQueue[1];
        chunkQueues.compute(key, (_, existing) -> {
            if (!acceptingWork.get() || !loadedChunks.isLoaded(key)) {
                return existing;
            }
            ChunkQueue queue = existing != null ? existing : new ChunkQueue();
            queue.tasks.offer(regionTask);
            if (queue.scheduled.compareAndSet(false, true)) {
                toSchedule[0] = queue;
            }
            return queue;
        });
        if (toSchedule[0] != null) {
            dispatchDrain(key, toSchedule[0]);
        }
        return true;
    }

    public int queuedChunkCount() {
        return chunkQueues.size();
    }

    private void dispatchDrain(ChunkKey key, ChunkQueue queue) {
        World world = Bukkit.getWorld(key.worldName());
        if (world == null || !plugin.isEnabled()) {
            chunkQueues.computeIfPresent(key, (_, current) -> {
                if (current == queue) {
                    current.tasks.clear();
                    current.scheduled.set(false);
                    return null;
                }
                return current;
            });
            return;
        }
        Bukkit.getRegionScheduler().execute(plugin, world, key.chunkX(), key.chunkZ(), () -> drainChunk(key, queue));
    }

    private void drainChunk(ChunkKey key, ChunkQueue queue) {
        int budget = maxActionsPerChunkDrain.get();
        int executed = 0;
        try {
            if (!loadedChunks.isLoaded(key)) {
                queue.tasks.clear();
                return;
            }
            Runnable task;
            while (executed < budget && (task = queue.tasks.poll()) != null) {
                executed++;
                try {
                    task.run();
                } catch (Throwable ex) {
                    plugin.getLogger().warning("RegionWorkDispatcher task failed in " + key + ": " + ex.getMessage());
                }
            }
        } finally {
            boolean[] reschedule = {false};
            chunkQueues.computeIfPresent(key, (_, current) -> {
                if (current != queue) {
                    return current;
                }
                if (!acceptingWork.get() || !loadedChunks.isLoaded(key)) {
                    current.tasks.clear();
                    current.scheduled.set(false);
                    return null;
                }
                if (!current.tasks.isEmpty()) {
                    reschedule[0] = true;
                    return current;
                }
                current.scheduled.set(false);
                return null;
            });
            if (reschedule[0]) {
                dispatchDrain(key, queue);
            }
        }
    }

    public void shutdown() {
        acceptingWork.set(false);
        chunkQueues.clear();
    }

    @Override
    public void close() {
        shutdown();
    }

    private static final class ChunkQueue {
        final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        final AtomicBoolean scheduled = new AtomicBoolean(false);
    }
}
