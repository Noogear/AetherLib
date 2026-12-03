package com.aether.hook.skin;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Shared Paper asynchronous skin resolver combining Paper {@link PlayerProfile} and optional
 * {@link SkinsRestorerBridge}, with zero PacketEvents coupling.
 */
public final class SkinService {

    public record ResolvedSkin(String value, @Nullable String signature) {
        public PlayerProfile toBukkitProfile(UUID uuid, String name) {
            PlayerProfile profile = Bukkit.createProfile(uuid, name);
            profile.setProperty(new ProfileProperty("textures", value, signature));
            return profile;
        }
    }

    public static final int DEFAULT_MAX_CACHE = 1024;
    public static final long DEFAULT_CACHE_TTL_MS = 30L * 60_000L;
    public static final long DEFAULT_NEGATIVE_CACHE_TTL_MS = 60_000L;

    private record CacheEntry(@Nullable ResolvedSkin skin, long expiresAtMs) {
        boolean isExpired(long now) {
            return expiresAtMs > 0L && now >= expiresAtMs;
        }
    }

    private final SkinsRestorerBridge skinsRestorer;
    private final Executor ioExecutor;
    private volatile int maxCacheSize;
    private volatile long cacheTtlMs;
    private volatile long negativeCacheTtlMs;
    private final ConcurrentHashMap<UUID, CacheEntry> playerCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CacheEntry> namedCache = new ConcurrentHashMap<>();

    public SkinService(SkinsRestorerBridge skinsRestorer, Executor ioExecutor) {
        this(skinsRestorer, ioExecutor, DEFAULT_MAX_CACHE, DEFAULT_CACHE_TTL_MS, DEFAULT_NEGATIVE_CACHE_TTL_MS);
    }

    public SkinService(
            SkinsRestorerBridge skinsRestorer,
            Executor ioExecutor,
            int maxCacheSize,
            long cacheTtlMs,
            long negativeCacheTtlMs
    ) {
        this.skinsRestorer = Objects.requireNonNull(skinsRestorer, "skinsRestorer");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.maxCacheSize = Math.max(16, maxCacheSize);
        this.cacheTtlMs = Math.max(0L, cacheTtlMs);
        this.negativeCacheTtlMs = Math.max(0L, negativeCacheTtlMs);
    }

    public void configureCache(int maxCacheSize, long cacheTtlMs, long negativeCacheTtlMs) {
        this.maxCacheSize = Math.max(16, maxCacheSize);
        this.cacheTtlMs = Math.max(0L, cacheTtlMs);
        this.negativeCacheTtlMs = Math.max(0L, negativeCacheTtlMs);
        evictIfNeeded(playerCache);
        evictIfNeeded(namedCache);
    }

    public int maxCacheSize() {
        return maxCacheSize;
    }

    public long cacheTtlMs() {
        return cacheTtlMs;
    }

    public long negativeCacheTtlMs() {
        return negativeCacheTtlMs;
    }

    public boolean isSkinsRestorerActive() {
        return skinsRestorer.isAvailable();
    }

    public void cachePlayerTextures(@Nullable Player player) {
        if (player == null) {
            return;
        }
        resolveMirrorFromLivePlayer(player);
    }

    public void invalidatePlayer(@Nullable UUID playerId) {
        if (playerId != null) {
            playerCache.remove(playerId);
        }
    }

    public Optional<ResolvedSkin> getCachedPlayer(UUID playerId) {
        CacheEntry entry = getLiveEntry(playerCache, playerId);
        return entry != null ? Optional.ofNullable(entry.skin()) : Optional.empty();
    }

    public Optional<ResolvedSkin> getCachedNamed(@Nullable String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Optional.empty();
        }
        CacheEntry entry = getLiveEntry(namedCache, identifier.trim().toLowerCase(Locale.ROOT));
        return entry != null ? Optional.ofNullable(entry.skin()) : Optional.empty();
    }

    public Optional<ResolvedSkin> resolveMirror(@Nullable Player owner) {
        if (owner == null) {
            return Optional.empty();
        }
        return resolveMirror(owner.getUniqueId(), owner.getName());
    }

    public Optional<ResolvedSkin> resolveMirror(UUID ownerId, @Nullable String ownerName) {
        CacheEntry cached = getLiveEntry(playerCache, ownerId);
        if (cached != null) {
            return Optional.ofNullable(cached.skin());
        }
        if (Bukkit.getServer() != null) {
            Player online = Bukkit.getPlayer(ownerId);
            if (online != null) {
                Optional<ResolvedSkin> live = resolveMirrorFromLivePlayer(online);
                if (live.isPresent()) {
                    return live;
                }
            }
        }
        if (ownerName != null && !ownerName.isBlank()) {
            Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.getPlayerSkin(ownerId, ownerName);
            if (sr.isPresent()) {
                ResolvedSkin skin = new ResolvedSkin(sr.get().value(), sr.get().signature());
                putPlayer(ownerId, ownerName, skin);
                return Optional.of(skin);
            }
        }
        return Optional.empty();
    }

    private Optional<ResolvedSkin> resolveMirrorFromLivePlayer(Player owner) {
        UUID uuid = owner.getUniqueId();
        try {
            Optional<ResolvedSkin> fromProfile = extractFromProfile(owner.getPlayerProfile());
            if (fromProfile.isPresent()) {
                putPlayer(uuid, owner.getName(), fromProfile.get());
                return fromProfile;
            }
        } catch (Throwable ignored) {
        }
        Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.getPlayerSkin(uuid, owner.getName());
        if (sr.isPresent()) {
            ResolvedSkin resolved = new ResolvedSkin(sr.get().value(), sr.get().signature());
            putPlayer(uuid, owner.getName(), resolved);
            return Optional.of(resolved);
        }
        return Optional.empty();
    }

    public CompletableFuture<Optional<ResolvedSkin>> resolveAsync(@Nullable SkinSource source, UUID ownerId, @Nullable String ownerName) {
        if (source == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        if (source instanceof SkinSource.Texture tex) {
            return CompletableFuture.completedFuture(Optional.of(new ResolvedSkin(tex.value(), tex.signature())));
        }
        if (source instanceof SkinSource.Mirror) {
            Optional<ResolvedSkin> sync = resolveMirror(ownerId, ownerName);
            if (sync.isPresent()) {
                return CompletableFuture.completedFuture(sync);
            }
            return resolvePlayerAsync(ownerId, ownerName != null ? ownerName : "");
        }
        if (source instanceof SkinSource.Named named) {
            return resolveByNameAsync(named.identifier());
        }
        return CompletableFuture.completedFuture(Optional.empty());
    }

    public @Nullable ResolvedSkin resolveInstant(@Nullable SkinSource source, UUID ownerId, @Nullable String ownerName) {
        if (source == null) {
            return null;
        }
        if (source instanceof SkinSource.Texture tex) {
            return new ResolvedSkin(tex.value(), tex.signature());
        }
        if (source instanceof SkinSource.Mirror) {
            return resolveMirror(ownerId, ownerName).orElse(null);
        }
        if (source instanceof SkinSource.Named named) {
            return getCachedNamed(named.identifier()).orElse(null);
        }
        return null;
    }

    public CompletableFuture<Optional<ResolvedSkin>> resolvePlayerAsync(UUID playerId, String playerName) {
        CacheEntry cached = getLiveEntry(playerCache, playerId);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.ofNullable(cached.skin()));
        }
        return CompletableFuture.supplyAsync(() -> {
            Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.getPlayerSkin(playerId, playerName);
            if (sr.isPresent()) {
                ResolvedSkin skin = new ResolvedSkin(sr.get().value(), sr.get().signature());
                putPlayer(playerId, playerName, skin);
                return Optional.of(skin);
            }
            if (Bukkit.getServer() != null) {
                try {
                    PlayerProfile profile = Bukkit.createProfile(playerId, playerName);
                    if (profile.complete(true)) {
                        Optional<ResolvedSkin> resolved = extractFromProfile(profile);
                        if (resolved.isPresent()) {
                            putPlayer(playerId, playerName, resolved.get());
                            return resolved;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            putNegative(playerCache, playerId);
            return Optional.empty();
        }, ioExecutor);
    }

    public CompletableFuture<Optional<ResolvedSkin>> resolveByNameAsync(String skinNameOrUrl) {
        if (skinNameOrUrl == null || skinNameOrUrl.isBlank()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String key = skinNameOrUrl.trim().toLowerCase(Locale.ROOT);
        CacheEntry cached = getLiveEntry(namedCache, key);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.ofNullable(cached.skin()));
        }
        return CompletableFuture.supplyAsync(() -> {
            CacheEntry rechecked = getLiveEntry(namedCache, key);
            if (rechecked != null) {
                return Optional.ofNullable(rechecked.skin());
            }
            String input = stripPrefix(skinNameOrUrl.trim());
            Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.findOrCreateSkin(input);
            if (sr.isPresent()) {
                ResolvedSkin resolved = new ResolvedSkin(sr.get().value(), sr.get().signature());
                putNamed(key, resolved);
                return Optional.of(resolved);
            }
            if (!input.startsWith("http://") && !input.startsWith("https://") && Bukkit.getServer() != null) {
                try {
                    PlayerProfile profile = Bukkit.createProfile(input);
                    if (profile.complete(true)) {
                        Optional<ResolvedSkin> resolved = extractFromProfile(profile);
                        if (resolved.isPresent()) {
                            putNamed(key, resolved.get());
                            return resolved;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            putNegative(namedCache, key);
            return Optional.empty();
        }, ioExecutor);
    }

    public void clearCache() {
        playerCache.clear();
        namedCache.clear();
    }

    private <K> @Nullable CacheEntry getLiveEntry(ConcurrentHashMap<K, CacheEntry> map, K key) {
        CacheEntry entry = map.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.isExpired(System.currentTimeMillis())) {
            map.remove(key, entry);
            return null;
        }
        return entry;
    }

    private void putPlayer(UUID uuid, @Nullable String name, ResolvedSkin skin) {
        evictIfNeeded(playerCache);
        long exp = cacheTtlMs > 0L ? System.currentTimeMillis() + cacheTtlMs : 0L;
        playerCache.put(uuid, new CacheEntry(skin, exp));
        if (name != null && !name.isBlank()) {
            putNamed(name.trim().toLowerCase(Locale.ROOT), skin);
        }
    }

    private void putNamed(String key, ResolvedSkin skin) {
        evictIfNeeded(namedCache);
        long exp = cacheTtlMs > 0L ? System.currentTimeMillis() + cacheTtlMs : 0L;
        namedCache.put(key, new CacheEntry(skin, exp));
    }

    private <K> void putNegative(ConcurrentHashMap<K, CacheEntry> map, K key) {
        long negTtl = this.negativeCacheTtlMs;
        if (negTtl <= 0L) {
            return;
        }
        evictIfNeeded(map);
        map.put(key, new CacheEntry(null, System.currentTimeMillis() + negTtl));
    }

    private static String stripPrefix(String raw) {
        if (raw.regionMatches(true, 0, "name:", 0, 5)) {
            return raw.substring(5).trim();
        }
        if (raw.regionMatches(true, 0, "url:", 0, 4)) {
            return raw.substring(4).trim();
        }
        return raw;
    }

    private static Optional<ResolvedSkin> extractFromProfile(@Nullable PlayerProfile profile) {
        if (profile == null) {
            return Optional.empty();
        }
        for (ProfileProperty prop : profile.getProperties()) {
            if ("textures".equals(prop.getName()) && prop.getValue() != null && !prop.getValue().isBlank()) {
                return Optional.of(new ResolvedSkin(prop.getValue(), prop.getSignature()));
            }
        }
        return Optional.empty();
    }

    private void evictIfNeeded(ConcurrentHashMap<?, CacheEntry> map) {
        if (map.size() < maxCacheSize) {
            return;
        }
        long now = System.currentTimeMillis();
        map.entrySet().removeIf(e -> e.getValue().isExpired(now));
        if (map.size() >= maxCacheSize) {
            map.clear();
        }
    }
}
