package com.aether.runtime.spatial;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;

/**
 * Immutable block coordinate key without holding strong {@link World} references.
 */
public record BlockPos(String world, int x, int y, int z) {

    public BlockPos {
        Objects.requireNonNull(world, "world");
        world = world.toLowerCase(Locale.ROOT);
    }

    public static BlockPos of(Location location) {
        World w = location.getWorld();
        if (w == null) {
            throw new IllegalArgumentException("Location world cannot be null");
        }
        return new BlockPos(w.getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    public int chunkX() {
        return x >> 4;
    }

    public int chunkZ() {
        return z >> 4;
    }

    public long packedChunkKey() {
        return packChunkKey(chunkX(), chunkZ());
    }

    public ChunkKey chunkKey() {
        return new ChunkKey(world, chunkX(), chunkZ());
    }

    public @Nullable Location toLocation() {
        World w = Bukkit.getWorld(world);
        return w != null ? new Location(w, x, y, z) : null;
    }

    public static long packChunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    public static int unpackChunkX(long packed) {
        return (int) (packed >> 32);
    }

    public static int unpackChunkZ(long packed) {
        return (int) packed;
    }
}
