package com.aether.advancement.model;

import org.jetbrains.annotations.Nullable;

public record ResetOptions(@Nullable String nodeId, boolean includeClaims, boolean includeContributions) {
    public static ResetOptions all() {
        return new ResetOptions(null, false, true);
    }

    public static ResetOptions allWithClaims() {
        return new ResetOptions(null, true, true);
    }

    public static ResetOptions node(String nodeId, boolean includeClaims) {
        return new ResetOptions(nodeId, includeClaims, true);
    }
}
