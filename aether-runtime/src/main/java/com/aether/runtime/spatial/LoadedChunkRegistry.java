package com.aether.runtime.spatial;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.StampedLock;

/**
 * Lock-free optimistic-read index of currently loaded chunks maintained via Bukkit chunk lifecycle
 * events, allowing async worker shards to check chunk residency without calling Bukkit world APIs.
 */
public final class LoadedChunkRegistry {

    private final ConcurrentHashMap<String, WorldChunks> worlds = new ConcurrentHashMap<>();

    public void seedFromLoadedWorlds() {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (World world : Bukkit.getWorlds()) {
            String key = normalize(world.getName());
            WorldChunks holder = worlds.computeIfAbsent(key, ignored -> new WorldChunks());
            Chunk[] loaded = world.getLoadedChunks();
            long stamp = holder.lock.writeLock();
            try {
                for (Chunk chunk : loaded) {
                    holder.chunkKeys.add(BlockPos.packChunkKey(chunk.getX(), chunk.getZ()));
                }
            } finally {
                holder.lock.unlockWrite(stamp);
            }
        }
    }

    public void markLoaded(String worldName, int chunkX, int chunkZ) {
        WorldChunks holder = worlds.computeIfAbsent(normalize(worldName), ignored -> new WorldChunks());
        long key = BlockPos.packChunkKey(chunkX, chunkZ);
        long stamp = holder.lock.writeLock();
        try {
            holder.chunkKeys.add(key);
        } finally {
            holder.lock.unlockWrite(stamp);
        }
    }

    public void markUnloaded(String worldName, int chunkX, int chunkZ) {
        WorldChunks holder = worlds.get(normalize(worldName));
        if (holder == null) {
            return;
        }
        long key = BlockPos.packChunkKey(chunkX, chunkZ);
        long stamp = holder.lock.writeLock();
        try {
            holder.chunkKeys.remove(key);
        } finally {
            holder.lock.unlockWrite(stamp);
        }
    }

    public void removeWorld(String worldName) {
        worlds.remove(normalize(worldName));
    }

    public boolean isLoaded(BlockPos pos) {
        return isLoaded(pos.world(), pos.chunkX(), pos.chunkZ());
    }

    public boolean isLoaded(ChunkKey key) {
        return isLoaded(key.worldName(), key.chunkX(), key.chunkZ());
    }

    public boolean isLoaded(String worldName, int chunkX, int chunkZ) {
        WorldChunks holder = worlds.get(normalize(worldName));
        if (holder == null) {
            return false;
        }
        long key = BlockPos.packChunkKey(chunkX, chunkZ);
        long stamp = holder.lock.tryOptimisticRead();
        boolean result = holder.chunkKeys.contains(key);
        if (!holder.lock.validate(stamp)) {
            stamp = holder.lock.readLock();
            try {
                result = holder.chunkKeys.contains(key);
            } finally {
                holder.lock.unlockRead(stamp);
            }
        }
        return result;
    }

    public void clear() {
        worlds.clear();
    }

    private static String normalize(String worldName) {
        return worldName.toLowerCase(Locale.ROOT);
    }

    private static final class WorldChunks {
        final StampedLock lock = new StampedLock();
        final LongOpenHashSet chunkKeys = new LongOpenHashSet(256);
    }
}
