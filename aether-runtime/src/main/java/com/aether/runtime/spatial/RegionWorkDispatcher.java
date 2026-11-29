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
 *
 * <p>Groups queued region-thread tasks by {@link ChunkKey}—chunks never span multiple Folia
 * regions—and caps the number of world-mutating actions executed per chunk drain cycle so dense
 * farms or automated actors cannot starve region or main ticks.
 */
public final class RegionWorkDispatcher {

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
        ChunkQueue queue = chunkQueues.computeIfAbsent(key, ignored -> new ChunkQueue());
        queue.tasks.offer(regionTask);
        scheduleDrain(key, queue);
        return true;
    }

    private void scheduleDrain(ChunkKey key, ChunkQueue queue) {
        if (!queue.scheduled.compareAndSet(false, true)) {
            return;
        }
        World world = Bukkit.getWorld(key.worldName());
        if (world == null || !plugin.isEnabled()) {
            queue.scheduled.set(false);
            chunkQueues.remove(key, queue);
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
            queue.scheduled.set(false);
            if (!queue.tasks.isEmpty() && acceptingWork.get() && loadedChunks.isLoaded(key)) {
                scheduleDrain(key, queue);
            } else if (queue.tasks.isEmpty()) {
                chunkQueues.remove(key, queue);
            }
        }
    }

    public void shutdown() {
        acceptingWork.set(false);
        chunkQueues.clear();
    }

    private static final class ChunkQueue {
        final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        final AtomicBoolean scheduled = new AtomicBoolean(false);
    }
}
