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

    /** Matches Paper {@link org.bukkit.Chunk#getChunkKey(int, int)} bit order (Z high, X low). */
    public static long packChunkKey(int chunkX, int chunkZ) {
        return (chunkX & 0xFFFFFFFFL) | (((long) chunkZ) << 32);
    }

    public static int unpackChunkX(long packed) {
        return (int) packed;
    }

    public static int unpackChunkZ(long packed) {
        return (int) (packed >> 32);
    }

    public double centerX() {
        return x + 0.5;
    }

    public double centerZ() {
        return z + 0.5;
    }

    public long distanceSquared(BlockPos other) {
        long dx = (long) x - other.x;
        long dy = (long) y - other.y;
        long dz = (long) z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }

    public double distance(BlockPos other) {
        return Math.sqrt(distanceSquared(other));
    }

    public @Nullable Location toBlockLocation() {
        return toLocation();
    }

    public @Nullable Location toCenterLocation() {
        World w = Bukkit.getWorld(world);
        return w != null ? new Location(w, x + 0.5, y, z + 0.5) : null;
    }

    public boolean isSameWorld(BlockPos other) {
        return other != null && world.equalsIgnoreCase(other.world);
    }

    public String serialize() {
        return world + "," + x + "," + y + "," + z;
    }

    public static BlockPos deserialize(String serialized) {
        Objects.requireNonNull(serialized, "serialized");
        String[] parts = serialized.split(",");
        if (parts.length != 4) {
            throw new IllegalArgumentException("Invalid BlockPos: " + serialized);
        }
        return new BlockPos(
                parts[0].trim(),
                Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim()),
                Integer.parseInt(parts[3].trim())
        );
    }
}
