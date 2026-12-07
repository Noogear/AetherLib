package com.aether.world.backend;

import com.aether.world.api.BiomeFillOptions;
import org.bukkit.Chunk;
import org.bukkit.Material;

import java.util.EnumMap;
import java.util.Map;
import org.bukkit.World;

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
    public static Map<Material, Long> countBlocks(Chunk chunk) {
        var snapshot = chunk.getChunkSnapshot(false, false, false);
        World world = chunk.getWorld();
        Map<Material, Long> counts = new EnumMap<>(Material.class);
        int minY = world.getMinHeight();
        for (int y0 = minY; y0 < world.getMaxHeight(); y0 += 16) {
            if (snapshot.isSectionEmpty((y0 - minY) >> 4)) {
                counts.merge(Material.AIR, 4096L, Long::sum);
                continue;
            }
            for (int y = y0; y < y0 + 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        counts.merge(snapshot.getBlockType(x, y, z), 1L, Long::sum);
                    }
                }
            }
        }
        return counts;
    }
}
