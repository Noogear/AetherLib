package com.aether.hook.permission;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

public record FeaturePermissionGate(boolean enforce, @Nullable String bypassPermission,
                                    Map<String, String> featureNodes) {
    public static final FeaturePermissionGate ALLOW_ALL = new FeaturePermissionGate(false, null, Map.of());

    public FeaturePermissionGate {
        featureNodes = Map.copyOf(featureNodes);
    }

    public boolean allows(@Nullable Player player, String featureId) {
        return allowsNode(player, nodeFor(featureId, null));
    }

    public boolean allowsNode(@Nullable Player player, @Nullable String node) {
        return allowsNode(player, enforce, bypassPermission, node);
    }

    public static boolean allowsNode(@Nullable Player player, boolean enforce, @Nullable String bypassPermission,
                                     @Nullable String node) {
        return player != null && (!enforce
                || (bypassPermission != null && !bypassPermission.isBlank() && player.hasPermission(bypassPermission))
                || node == null || node.isBlank() || player.hasPermission(node));
    }

    public @Nullable String nodeFor(String featureId, @Nullable String fallback) {
        return featureNodes.getOrDefault(featureId, fallback);
    }
}
