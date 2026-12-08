package com.aether.world.backend;

import com.aether.world.api.BiomeFillOptions;
import org.bukkit.Chunk;
import org.bukkit.World;

/** Lean Paper-API fallback backend used when direct MC 26.3 access is disabled or unavailable on a fork. */
public final class PurePaperApiWorldOps {
    private PurePaperApiWorldOps() {}

    public static void fillBiomes(Chunk chunk, BiomeFillOptions options) {
        World world = chunk.getWorld();
        int baseX = chunk.getX() << 4;
        int baseZ = chunk.getZ() << 4;
        int minX = Math.max(baseX, options.minX());
        int maxX = Math.min(baseX + 15, options.maxX());
        int minZ = Math.max(baseZ, options.minZ());
        int maxZ = Math.min(baseZ + 15, options.maxZ());
        int minY = Math.max(world.getMinHeight(), options.minY());
        int maxY = Math.min(world.getMaxHeight() - 1, options.maxY());
        for (int y = minY >> 2; y <= maxY >> 2; y++) {
            for (int z = minZ >> 2; z <= maxZ >> 2; z++) {
                for (int x = minX >> 2; x <= maxX >> 2; x++) {
                    world.setBiome(Math.max(minX, x << 2), Math.max(minY, y << 2), Math.max(minZ, z << 2),
                            options.biome());
                }
            }
        }
    }
}
