package com.aether.world;

import java.util.Set;

public record WorldEngineConfig(Mode mode, int writeChunksPerTick, int clearChunksPerTick, int writeTimeBudgetMs,
                                int clearTimeBudgetMs, int schematicCacheSize, boolean clearCustomChunkData,
                                Set<String> preservedChunkDataNamespaces) {
    public enum Mode { AUTO, FAST, COMPATIBLE }

    public WorldEngineConfig {
        preservedChunkDataNamespaces = preservedChunkDataNamespaces == null
                ? Set.of() : preservedChunkDataNamespaces.stream()
                .map(name -> name.trim().toLowerCase(java.util.Locale.ROOT))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
