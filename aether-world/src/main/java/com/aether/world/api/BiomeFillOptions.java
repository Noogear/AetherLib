package com.aether.world.api;

import org.bukkit.block.Biome;

import java.util.Objects;

public record BiomeFillOptions(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, Biome biome,
                               boolean onlyLoaded, boolean generateMissing, boolean refreshClients) {
    public BiomeFillOptions {
        Objects.requireNonNull(biome, "biome");
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Invalid biome bounds");
        }
    }
}
