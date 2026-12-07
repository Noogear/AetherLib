package com.aether.world.api;

import org.bukkit.block.Biome;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;

public record ChunkWipeOptions(@Nullable Collection<Long> dirtyChunks, @Nullable Biome resetBiome,
                               boolean unloadColdChunks) {
    public ChunkWipeOptions {
        dirtyChunks = dirtyChunks == null ? null : List.copyOf(dirtyChunks);
    }
}
