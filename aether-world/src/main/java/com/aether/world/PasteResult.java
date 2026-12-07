package com.aether.world;

import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;

public record PasteResult(
        int blocksPlaced,
        int entitiesSpawned,
        long elapsedMillis,
        Set<Long> affectedChunks,
        int @Nullable [] anchorOffset,
        Map<String, Integer> blockCounts,
        @Nullable PasteBounds pastedBounds
) {
    public record PasteBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    }

    public PasteResult {
        affectedChunks = affectedChunks != null ? Set.copyOf(affectedChunks) : Set.of();
        blockCounts = blockCounts != null ? Map.copyOf(blockCounts) : Map.of();
    }

    public PasteResult(int blocksPlaced, int entitiesSpawned, long elapsedMillis) {
        this(blocksPlaced, entitiesSpawned, elapsedMillis, Set.of(), null, Map.of(), null);
    }

    public PasteResult(
            int blocksPlaced,
            int entitiesSpawned,
            long elapsedMillis,
            Set<Long> affectedChunks,
            int @Nullable [] anchorOffset
    ) {
        this(blocksPlaced, entitiesSpawned, elapsedMillis, affectedChunks, anchorOffset, Map.of(), null);
    }
}
