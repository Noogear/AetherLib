package com.aether.world.api;

import org.bukkit.Material;

import java.util.Map;

public record BlockCountResult(String backendId, Map<Material, Long> counts, int chunks, long elapsedMillis) {
    public BlockCountResult {
        counts = Map.copyOf(counts);
    }
}
