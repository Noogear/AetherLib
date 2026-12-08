package com.aether.hook.permission;

import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure Bukkit cached permission and numeric limit resolver supporting both prefix nodes
 * (e.g. {@code myplugin.limit.15}) and named group limits with bounded short-TTL Caffeine caching.
 */
public final class PermissionLimitResolver {

    public static final long DEFAULT_TTL_MS = 3_000L;
    private static final int MAX_PLAYERS = 4_096;

    private final long cacheTtlMs;
    private final long cacheTtlNanos;
    private final ConcurrentHashMap<UUID, PlayerLimits> players = new ConcurrentHashMap<>();

    public PermissionLimitResolver() {
        this(DEFAULT_TTL_MS);
    }

    public PermissionLimitResolver(long cacheTtlMs) {
        this.cacheTtlMs = Math.max(250L, cacheTtlMs);
        this.cacheTtlNanos = this.cacheTtlMs * 1_000_000L;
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

        UUID uuid = player.getUniqueId();
        long now = uuid != null ? System.nanoTime() : 0L;
        PlayerLimits entry = uuid != null ? players.get(uuid) : null;
        if (entry != null) {
            TimedInt cached = entry.ints.get(cacheNamespace);
            if (cached != null && now - cached.expiresAtNanos < 0L) {
                return cached.value;
            }
        }

        int best = defaultLimit;
        if (groupLimits != null) {
            for (Map.Entry<String, Integer> e : groupLimits.entrySet()) {
                if (e.getValue() != null && e.getValue() > best && hasPermission(player, e.getKey())) {
                    best = e.getValue();
                }
            }
        }
        if (numericPrefix != null && !numericPrefix.isBlank()) {
            best = Math.max(best, parseHighestPrefixLimit(player, numericPrefix, best));
        }

        if (uuid != null) {
            entry(uuid).ints.put(cacheNamespace, new TimedInt(best, now + cacheTtlNanos));
        }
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
        UUID uuid = player.getUniqueId();
        long now = uuid != null ? System.nanoTime() : 0L;
        PlayerLimits entry = uuid != null ? players.get(uuid) : null;
        if (entry != null) {
            TimedDouble cached = entry.doubles.get(cacheNamespace);
            if (cached != null && now - cached.expiresAtNanos < 0L) {
                return cached.value;
            }
        }
        double best = defaultLimit;
        if (groupLimits != null) {
            for (Map.Entry<String, Double> e : groupLimits.entrySet()) {
                Double val = e.getValue();
                if (val != null && Double.isFinite(val) && val > best && hasPermission(player, e.getKey())) {
                    best = val;
                }
            }
        }
        if (numericPrefix != null && !numericPrefix.isBlank()) {
            best = Math.max(best, parseHighestDoublePrefixLimit(player, numericPrefix, best, allowUnlimited));
        }
        if (uuid != null) {
            entry(uuid).doubles.put(cacheNamespace, new TimedDouble(best, now + cacheTtlNanos));
        }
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
            players.remove(playerId);
        }
    }

    public void invalidateAll() {
        players.clear();
    }

    private PlayerLimits entry(UUID playerId) {
        PlayerLimits existing = players.get(playerId);
        if (existing != null) return existing;
        if (players.size() >= MAX_PLAYERS) players.clear();
        return players.computeIfAbsent(playerId, _ -> new PlayerLimits());
    }

    private record TimedInt(int value, long expiresAtNanos) {}
    private record TimedDouble(double value, long expiresAtNanos) {}

    private static final class PlayerLimits {
        final ConcurrentHashMap<String, TimedInt> ints = new ConcurrentHashMap<>(4);
        final ConcurrentHashMap<String, TimedDouble> doubles = new ConcurrentHashMap<>(4);
    }
}
