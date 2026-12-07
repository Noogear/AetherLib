package com.aether.hook.permission;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure Bukkit cached permission and numeric limit resolver supporting both prefix nodes
 * (e.g. {@code myplugin.limit.15}) and named group limits with bounded short-TTL Caffeine caching.
 */
public final class PermissionLimitResolver {

    public static final long DEFAULT_TTL_MS = 3_000L;
    private static final int MAX_ENTRIES = 16_384;

    private final long cacheTtlMs;
    private final Cache<CacheKey, Integer> cache;
    private final Cache<CacheKey, Double> doubleCache;

    public PermissionLimitResolver() {
        this(DEFAULT_TTL_MS);
    }

    public PermissionLimitResolver(long cacheTtlMs) {
        this.cacheTtlMs = Math.max(250L, cacheTtlMs);
        Duration ttl = Duration.ofMillis(this.cacheTtlMs);
        this.cache = Caffeine.newBuilder().maximumSize(MAX_ENTRIES).expireAfterWrite(ttl).build();
        this.doubleCache = Caffeine.newBuilder().maximumSize(MAX_ENTRIES).expireAfterWrite(ttl).build();
    }

    public long cacheTtlMs() {
        return cacheTtlMs;
    }

    public boolean hasPermission(Player player, @Nullable String permission) {
        if (permission == null || permission.isBlank()) {
            return true;
        }
        return player.hasPermission(permission);
    }

    /**
     * Resolves the highest numeric limit granted to {@code player} across:
     * <ol>
     *   <li>{@code bypassPermission} &rarr; {@link Integer#MAX_VALUE}</li>
     *   <li>explicit {@code groupLimits} map (permission &rarr; max value)</li>
     *   <li>numeric suffix permissions matching {@code numericPrefix} (e.g. {@code "myplugin.limit."})</li>
     *   <li>{@code defaultLimit} fallback</li>
     * </ol>
     */
    public int resolveMaxLimit(
            Player player,
            String cacheNamespace,
            @Nullable String bypassPermission,
            @Nullable String numericPrefix,
            @Nullable Map<String, Integer> groupLimits,
            int defaultLimit
    ) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(cacheNamespace, "cacheNamespace");
        if (bypassPermission != null && !bypassPermission.isBlank() && hasPermission(player, bypassPermission)) {
            return Integer.MAX_VALUE;
        }

        CacheKey key = new CacheKey(player.getUniqueId(), cacheNamespace);
        Integer cached = cache.getIfPresent(key);
        if (cached != null) {
            return cached;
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

        cache.put(key, best);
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
                String suffix = perm.substring(prefixLen).trim();
                if ("*".equals(suffix) || "unlimited".equalsIgnoreCase(suffix) || "-1".equals(suffix)) {
                    return Integer.MAX_VALUE;
                }
                try {
                    int parsed = Integer.parseInt(suffix);
                    if (parsed > best) {
                        best = parsed;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return best;
    }

    public double resolveMaxDoubleLimit(
            Player player,
            String cacheNamespace,
            @Nullable String bypassPermission,
            @Nullable String numericPrefix,
            @Nullable Map<String, Double> groupLimits,
            double defaultLimit
    ) {
        return resolveMaxDoubleLimit(player, cacheNamespace, bypassPermission, numericPrefix, groupLimits, defaultLimit, false);
    }

    public double resolveMaxDoubleLimit(
            Player player,
            String cacheNamespace,
            @Nullable String bypassPermission,
            @Nullable String numericPrefix,
            @Nullable Map<String, Double> groupLimits,
            double defaultLimit,
            boolean allowUnlimited
    ) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(cacheNamespace, "cacheNamespace");
        if (allowUnlimited && bypassPermission != null && !bypassPermission.isBlank() && hasPermission(player, bypassPermission)) {
            return Double.POSITIVE_INFINITY;
        }
        CacheKey key = new CacheKey(player.getUniqueId(), cacheNamespace);
        Double cached = doubleCache.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        double best = defaultLimit;
        if (groupLimits != null) {
            for (Map.Entry<String, Double> entry : groupLimits.entrySet()) {
                Double val = entry.getValue();
                if (val != null && Double.isFinite(val) && val > best && hasPermission(player, entry.getKey())) {
                    best = val;
                }
            }
        }
        if (numericPrefix != null && !numericPrefix.isBlank()) {
            best = Math.max(best, parseHighestDoublePrefixLimit(player, numericPrefix, best, allowUnlimited));
        }
        doubleCache.put(key, best);
        return best;
    }

    public static double parseHighestDoublePrefixLimit(Player player, String prefix, double baseValue) {
        return parseHighestDoublePrefixLimit(player, prefix, baseValue, false);
    }

    public static double parseHighestDoublePrefixLimit(
            Player player,
            String prefix,
            double baseValue,
            boolean allowUnlimited
    ) {
        double best = baseValue;
        int prefixLen = prefix.length();
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            if (!info.getValue()) {
                continue;
            }
            String perm = info.getPermission();
            if (perm.length() > prefixLen && perm.startsWith(prefix)) {
                String rawSuffix = perm.substring(prefixLen).trim();
                if (allowUnlimited && ("*".equals(rawSuffix) || "unlimited".equalsIgnoreCase(rawSuffix) || "-1".equals(rawSuffix))) {
                    return Double.POSITIVE_INFINITY;
                }
                String suffix = rawSuffix.replace('_', '.');
                try {
                    double parsed = Double.parseDouble(suffix);
                    if (Double.isFinite(parsed) && parsed > best) {
                        best = parsed;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return best;
    }

    public void invalidatePlayer(@Nullable UUID playerId) {
        if (playerId != null) {
            cache.asMap().keySet().removeIf(k -> k.playerId.equals(playerId));
            doubleCache.asMap().keySet().removeIf(k -> k.playerId.equals(playerId));
        }
    }

    public void invalidateAll() {
        cache.invalidateAll();
        doubleCache.invalidateAll();
    }

    private record CacheKey(UUID playerId, String namespace) {
    }
}
