package com.aether.world;

import java.util.Map;

public record WorldEngineDiagnostics(String backendId, Map<String, String> capabilities) {
    public WorldEngineDiagnostics {
        capabilities = Map.copyOf(capabilities);
    }
}
