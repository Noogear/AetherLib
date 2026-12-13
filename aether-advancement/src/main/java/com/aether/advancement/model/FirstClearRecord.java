package com.aether.advancement.model;

import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;

import java.util.Objects;

public record FirstClearRecord(
        String nodeId,
        ScopeType ownerType,
        Object ownerKey,
        String displayName,
        long achievedAt
) {
    public FirstClearRecord {
        Objects.requireNonNull(nodeId, "nodeId");
        Objects.requireNonNull(ownerType, "ownerType");
        ownerKey = ScopedStateStore.normalizeScopeKey(ownerType, ownerKey);
        displayName = displayName == null ? "" : displayName;
    }
}
