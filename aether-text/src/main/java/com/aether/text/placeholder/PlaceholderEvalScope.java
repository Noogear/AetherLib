package com.aether.text.placeholder;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Lightweight, re-entrant, thread-local deduplication scope for a single GUI render,
 * hologram refresh pass, or multi-channel rich message delivery.
 */
public final class PlaceholderEvalScope implements AutoCloseable {

    private static final int MAX_ENTRIES = 4096;
    private static final String NULL_SENTINEL = new String("\u0000NULL");
    private static final PlaceholderEvalScope REENTRANT_NOOP = new PlaceholderEvalScope(false);
    private static final ThreadLocal<@Nullable PlaceholderEvalScope> ACTIVE = new ThreadLocal<>();

    private final boolean ownsScope;
    private @Nullable Map<EvalKey, String> cache;
    private @Nullable Map<Object, Object> frameAttrs;

    private PlaceholderEvalScope(boolean ownsScope) {
        this.ownsScope = ownsScope;
    }

    public static PlaceholderEvalScope open() {
        if (ACTIVE.get() != null) {
            return REENTRANT_NOOP;
        }
        PlaceholderEvalScope scope = new PlaceholderEvalScope(true);
        ACTIVE.set(scope);
        return scope;
    }

    public static @Nullable PlaceholderEvalScope current() {
        return ACTIVE.get();
    }

    public @Nullable String resolveStandard(
            ExternalPlaceholderBackend backend,
            @Nullable Object pinnedHandle,
            boolean usePinnedHandle,
            @Nullable OfflinePlayer target,
            String identifier,
            String params
    ) {
        UUID targetId = target != null ? target.getUniqueId() : null;
        EvalKey key = new EvalKey(false, targetId, null, identifier, params);
        Map<EvalKey, String> map = ensureCache();
        String cached = map.get(key);
        if (cached != null) {
            return cached == NULL_SENTINEL ? null : cached;
        }
        String resolved = invokeStandard(backend, pinnedHandle, usePinnedHandle, target, identifier, params);
        if (map.size() < MAX_ENTRIES) {
            map.put(key, resolved != null ? resolved : NULL_SENTINEL);
        }
        return resolved;
    }

    public @Nullable String resolveRelational(
            ExternalPlaceholderBackend backend,
            @Nullable Object pinnedHandle,
            boolean usePinnedHandle,
            @Nullable Player viewer,
            @Nullable Player target,
            String identifier,
            String params
    ) {
        UUID viewerId = viewer != null ? viewer.getUniqueId() : null;
        UUID targetId = target != null ? target.getUniqueId() : null;
        EvalKey key = new EvalKey(true, viewerId, targetId, identifier, params);
        Map<EvalKey, String> map = ensureCache();
        String cached = map.get(key);
        if (cached != null) {
            return cached == NULL_SENTINEL ? null : cached;
        }
        String resolved = invokeRelational(backend, pinnedHandle, usePinnedHandle, viewer, target, identifier, params);
        if (map.size() < MAX_ENTRIES) {
            map.put(key, resolved != null ? resolved : NULL_SENTINEL);
        }
        return resolved;
    }

    static @Nullable String invokeStandard(
            ExternalPlaceholderBackend backend,
            @Nullable Object pinnedHandle,
            boolean usePinnedHandle,
            @Nullable OfflinePlayer target,
            String identifier,
            String params
    ) {
        try {
            if (usePinnedHandle) {
                return pinnedHandle != null ? backend.resolveWithHandle(pinnedHandle, target, params) : null;
            }
            return backend.resolve(target, identifier, params);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static @Nullable String invokeRelational(
            ExternalPlaceholderBackend backend,
            @Nullable Object pinnedHandle,
            boolean usePinnedHandle,
            @Nullable Player viewer,
            @Nullable Player target,
            String identifier,
            String params
    ) {
        if (viewer == null || target == null) {
            return null;
        }
        try {
            if (usePinnedHandle) {
                return pinnedHandle != null ? backend.resolveRelationalWithHandle(pinnedHandle, viewer, target, params) : null;
            }
            return backend.resolveRelational(viewer, target, identifier, params);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Map<EvalKey, String> ensureCache() {
        Map<EvalKey, String> m = this.cache;
        if (m == null) {
            m = new HashMap<>(16);
            this.cache = m;
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable T frameAttr(Object key) {
        return frameAttrs != null ? (T) frameAttrs.get(key) : null;
    }

    public void putFrameAttr(Object key, Object value) {
        if (frameAttrs == null) {
            frameAttrs = new HashMap<>(8);
        }
        if (frameAttrs.size() < 256) {
            frameAttrs.put(key, value);
        }
    }

    @SuppressWarnings("unchecked")
    public <T> T computeFrameAttr(Object key, java.util.function.Supplier<T> supplier) {
        if (frameAttrs == null) {
            frameAttrs = new HashMap<>(8);
        }
        Object existing = frameAttrs.get(key);
        if (existing != null) {
            return (T) existing;
        }
        T computed = supplier.get();
        if (computed != null && frameAttrs.size() < 256) {
            frameAttrs.put(key, computed);
        }
        return computed;
    }

    @Override
    public void close() {
        if (ownsScope) {
            ACTIVE.remove();
            if (cache != null) {
                cache.clear();
            }
            if (frameAttrs != null) {
                frameAttrs.clear();
            }
        }
    }

    private record EvalKey(
            boolean relational,
            @Nullable UUID firstId,
            @Nullable UUID secondId,
            String identifier,
            String params
    ) {
    }
}
