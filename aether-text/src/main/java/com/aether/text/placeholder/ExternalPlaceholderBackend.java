package com.aether.text.placeholder;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Zero-PAPI-dependency contract for external placeholder resolution (standard &amp; relational),
 * supporting lock-free handle pinning with generation-based invalidation.
 */
public interface ExternalPlaceholderBackend {

    default long generation() {
        return 0L;
    }

    default boolean isAvailable() {
        return true;
    }

    @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params);

    default @Nullable String resolveRelational(
            @Nullable Player viewer,
            @Nullable Player target,
            String identifier,
            String params
    ) {
        return null;
    }

    default @Nullable Object lookupEntryHandle(String identifier, @Nullable String staticParams) {
        return lookupHandle(identifier);
    }

    default @Nullable Object lookupEntryHandle(String identifier, @Nullable String staticParams, boolean relational) {
        return lookupEntryHandle(identifier, staticParams);
    }

    default @Nullable Object lookupHandle(String identifier) {
        return null;
    }

    default @Nullable String resolveWithHandle(Object handle, @Nullable OfflinePlayer target, String params) {
        return null;
    }

    default @Nullable String resolveRelationalWithHandle(
            Object handle,
            @Nullable Player viewer,
            @Nullable Player target,
            String params
    ) {
        return null;
    }
}
