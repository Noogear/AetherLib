package com.aether.hook.permission;

import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * High-speed cached permission and numeric limit resolver supporting both prefix nodes
 * (e.g. {@code myplugin.limit.15}) and named group limits, with optional {@link LuckPermsBridge}
 * invalidation and short-TTL fallback.
 */
public final class PermissionLimitResolver {

    private final long fallbackTtlMs;
    private volatile @Nullable LuckPermsBridge luckPerms;
    private final ConcurrentHashMap<CacheKey, CachedInt> cache = new ConcurrentHashMap<>();

    public PermissionLimitResolver(@Nullable LuckPermsBridge luckPerms) {
        this(luckPerms, 3_000L);
    }

    public PermissionLimitResolver(@Nullable LuckPermsBridge luckPerms, long fallbackTtlMs) {
        this.luckPerms = luckPerms;
        this.fallbackTtlMs = Math.max(250L, fallbackTtlMs);
    }

    public void attachLuckPerms(@Nullable LuckPermsBridge luckPerms) {
        this.luckPerms = luckPerms;
        cache.clear();
    }

    public boolean hasPermission(Player player, @Nullable String permission) {
        if (permission == null || permission.isBlank()) {
            return true;
        }
        LuckPermsBridge lp = this.luckPerms;
        if (lp != null && lp.isAvailable()) {
            return lp.hasPermission(player, permission);
        }
        return player.hasPermission(permission);
    }

    /**
     * Resolves the highest numeric limit granted to {@code player} across:
     * <ol>
     *   <li>{@code bypassPermission} &rarr; {@link Integer#MAX_VALUE}</li>
     *   <li>explicit {@code groupLimits} map (permission &rarr; max value)</li>
     *   <li>numeric suffix permissions matching {@code numericPrefix} (e.g. {@code "aetherminions.limit."})</li>
     *   <li>{@code defaultLimit} fallback</li>
     * </ol>
     */
    public int resolveMaxLimit(
            Player player,
            String cacheNamespace,
            @Nullable String bypassPermission,
            @Nullable String numericPrefix,
            Map<String, Integer> groupLimits,
            int defaultLimit
    ) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(cacheNamespace, "cacheNamespace");
        if (bypassPermission != null && !bypassPermission.isBlank() && hasPermission(player, bypassPermission)) {
            return Integer.MAX_VALUE;
        }

        CacheKey key = new CacheKey(player.getUniqueId(), cacheNamespace);
        long now = System.currentTimeMillis();
        CachedInt cached = cache.get(key);
        boolean lpActive = luckPerms != null && luckPerms.isAvailable();
        if (cached != null && (lpActive || (now - cached.timestampMs) < fallbackTtlMs)) {
            return cached.value;
        }

        int best = defaultLimit;
        if (groupLimits != null) {
            for (Map.Entry<String, Integer> entry : groupLimits.entrySet()) {
                if (entry.getValue() != null && entry.getValue() > best && hasPermission(player, entry.getKey())) {
                    best = entry.getValue();
                }
            }
        }
        if (numericPrefix != null && !numericPrefix.isBlank()) {
            best = Math.max(best, parseHighestPrefixLimit(player, numericPrefix, best));
        }

        cache.put(key, new CachedInt(best, now));
        return best;
    }

    public static int parseHighestPrefixLimit(Player player, String prefix, int baseValue) {
        int best = baseValue;
        int prefixLen = prefix.length();
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            if (!info.getValue()) {
                continue;
            }
            String perm = info.getPermission();
            if (perm.length() > prefixLen && perm.startsWith(prefix)) {
                try {
                    int parsed = Integer.parseInt(perm.substring(prefixLen));
                    if (parsed > best) {
                        best = parsed;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return best;
    }

    public void invalidatePlayer(UUID playerId) {
        if (playerId != null) {
            cache.keySet().removeIf(k -> k.playerId.equals(playerId));
        }
    }

    public void invalidateAll() {
        cache.clear();
    }

    private record CacheKey(UUID playerId, String namespace) {
    }

    private record CachedInt(int value, long timestampMs) {
    }
}
