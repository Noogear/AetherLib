package com.aether.world.api;

import java.util.Set;

public record BiomeFillResult(String backendId, Set<Long> affectedChunks, long elapsedMillis) {
    public BiomeFillResult {
        affectedChunks = Set.copyOf(affectedChunks);
    }
}
