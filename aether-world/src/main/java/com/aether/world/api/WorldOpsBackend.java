package com.aether.world.api;

import org.bukkit.Chunk;
import org.bukkit.Material;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public interface WorldOpsBackend {
    boolean fillBiomes(Chunk chunk, BiomeFillOptions options);

    Map<Material, Long> countBlocks(Chunk chunk);

    /** Returns null when the caller must use the regular block write path. */
    @org.jetbrains.annotations.Nullable CompletableFuture<Void> writeBlocks(Chunk chunk, List<BulkBlockPlan.BlockWrite> blocks);
}
