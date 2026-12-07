package com.aether.text.placeholder.registry;

import com.aether.text.placeholder.PlaceholderEvalScope;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class PlaceholderContext {
    private final @Nullable OfflinePlayer player;
    private final @Nullable Player viewer;
    private Map<ContextKey<?>, Object> attributes;

    PlaceholderContext(@Nullable OfflinePlayer player, @Nullable Player viewer) {
        this.player = player;
        this.viewer = viewer;
    }

    public @Nullable OfflinePlayer player() {
        return player;
    }

    public @Nullable Player onlinePlayer() {
        return player instanceof Player online ? online : player == null ? null : player.getPlayer();
    }

    public @Nullable Player viewer() {
        return viewer;
    }

    public boolean isPlayerRegionThread() {
        return ownsRegion(onlinePlayer());
    }

    public boolean isViewerRegionThread() {
        return ownsRegion(viewer);
    }

    public static boolean ownsRegion(@Nullable Player player) {
        return player != null && (Bukkit.getServer() == null || Bukkit.isOwnedByCurrentRegion(player));
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable T get(ContextKey<T> key) {
        if (attributes == null) {
            attributes = new HashMap<>();
        }
        if (attributes.containsKey(key)) {
            return (T) attributes.get(key);
        }
        PlaceholderEvalScope frame = PlaceholderEvalScope.current();
        T value = frame == null ? key.resolver().apply(this)
                : frame.computeFrameAttr(new FrameKey(key, id(player), id(viewer)), () -> key.resolver().apply(this));
        attributes.put(key, value);
        return value;
    }

    private static @Nullable UUID id(@Nullable OfflinePlayer player) {
        return player == null ? null : player.getUniqueId();
    }

    private record FrameKey(ContextKey<?> key, @Nullable UUID player, @Nullable UUID viewer) {
    }
}
