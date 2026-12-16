package com.aether.hook.skin;

import com.aether.runtime.hub.AetherServiceHub;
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
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Pure Paper asynchronous skin resolver powered by native {@link PlayerProfile},
 * bounded TTL caching, offline snapshot seeding, and live profile change detection.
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
    private static final Cache<String, PlayerProfile> TEXTURE_PROFILE_CACHE = Caffeine.newBuilder().maximumSize(512).build();

    public static @Nullable PlayerProfile textureProfile(@Nullable String base64, @Nullable String signature) {
        if (base64 == null || base64.isBlank() || Bukkit.getServer() == null) {
            return null;
        }
        String cacheKey = (signature != null && !signature.isBlank()) ? base64 + "|" + signature : base64;
        return TEXTURE_PROFILE_CACHE.get(cacheKey, _ -> {
            UUID id = UUID.nameUUIDFromBytes(cacheKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            PlayerProfile created = Bukkit.createProfile(id, "aether_head");
            created.setProperty(new ProfileProperty("textures", base64,
                    (signature != null && !signature.isBlank()) ? signature : null));
            return created;
        });
    }

    private record CacheEntry(@Nullable ResolvedSkin skin, long expiresAtMs) {
    }

    private volatile int maxCacheSize = DEFAULT_MAX_CACHE;
    private volatile long cacheTtlMs = DEFAULT_CACHE_TTL_MS;
    private volatile long negativeCacheTtlMs = DEFAULT_NEGATIVE_CACHE_TTL_MS;
    private final Cache<UUID, CacheEntry> playerCache = newSkinCache();
    private final Cache<String, CacheEntry> namedCache = newSkinCache();
    private final ConcurrentHashMap<UUID, CompletableFuture<Optional<ResolvedSkin>>> inFlightById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<Optional<ResolvedSkin>>> inFlightByName = new ConcurrentHashMap<>();

    public static SkinService sharedOrLocal(@Nullable Plugin owner) {
        if (owner == null) {
            return new SkinService();
        }
        return AetherServiceHub.forPlugin(owner).engine(SkinService.class, host -> {
            var skins = new SkinService();
            if (host.getName().equals("AetherLib") && host instanceof JavaPlugin plugin) {
                var config = plugin.getConfig();
                skins.configureCache(config.getInt("skin-cache.max-entries", DEFAULT_MAX_CACHE),
                        config.getLong("skin-cache.ttl-ms", DEFAULT_CACHE_TTL_MS),
                        config.getLong("skin-cache.negative-ttl-ms", DEFAULT_NEGATIVE_CACHE_TTL_MS));
            }
            return skins;
        });
    }

    public void configureCache(int maxCacheSize, long cacheTtlMs, long negativeCacheTtlMs) {
        this.maxCacheSize = Math.max(16, maxCacheSize);
        playerCache.policy().eviction().orElseThrow().setMaximum(this.maxCacheSize);
        namedCache.policy().eviction().orElseThrow().setMaximum(this.maxCacheSize);
        this.cacheTtlMs = Math.max(0L, cacheTtlMs);
        this.negativeCacheTtlMs = Math.max(0L, negativeCacheTtlMs);
    }

    public void cachePlayerTextures(@Nullable Player player) {
        if (player != null) {
            resolveMirrorFromLivePlayer(player);
        }
    }

    /**
     * Seeds a player's skin texture from persisted local storage so offline mirrors remain populated.
     */
    public void seedPlayerTexture(UUID playerId, @Nullable String playerName, String value, @Nullable String signature) {
        if (playerId == null || value == null || value.isBlank()) {
            return;
        }
        putPlayer(playerId, playerName, new ResolvedSkin(value, signature));
    }

    /**
     * Checks an online player's live {@link PlayerProfile} textures against cache and updates it if changed.
     *
     * @return {@code true} if the player's live texture changed compared to the cached value
     */
    public boolean refreshIfChanged(@Nullable Player player) {
        if (player == null) {
            return false;
        }
        Optional<ResolvedSkin> liveOpt = extractFromLivePlayer(player);
        if (liveOpt.isEmpty()) {
            return false;
        }
        ResolvedSkin live = liveOpt.get();
        CacheEntry prev = playerCache.getIfPresent(player.getUniqueId());
        ResolvedSkin oldSkin = prev != null ? prev.skin() : null;
        if (oldSkin != null && Objects.equals(oldSkin.value(), live.value()) && Objects.equals(oldSkin.signature(), live.signature())) {
            return false;
        }
        putPlayer(player.getUniqueId(), player.getName(), live);
        return oldSkin != null;
    }

    public void invalidatePlayer(@Nullable UUID playerId) {
        if (playerId != null) {
            playerCache.invalidate(playerId);
        }
    }

    public Optional<ResolvedSkin> getCachedPlayer(UUID playerId) {
        CacheEntry entry = playerCache.getIfPresent(playerId);
        return entry != null ? Optional.ofNullable(entry.skin()) : Optional.empty();
    }

    public Optional<ResolvedSkin> getCachedNamed(@Nullable String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Optional.empty();
        }
        CacheEntry entry = namedCache.getIfPresent(nameKey(identifier));
        return entry != null ? Optional.ofNullable(entry.skin()) : Optional.empty();
    }

    public Optional<ResolvedSkin> resolveMirror(@Nullable Player owner) {
        if (owner == null) {
            return Optional.empty();
        }
        return resolveMirror(owner.getUniqueId(), owner.getName());
    }

    public Optional<ResolvedSkin> resolveMirror(UUID ownerId, @Nullable String ownerName) {
        CacheEntry cached = playerCache.getIfPresent(ownerId);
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
        return Optional.empty();
    }

    private Optional<ResolvedSkin> resolveMirrorFromLivePlayer(Player owner) {
        Optional<ResolvedSkin> fromProfile = extractFromLivePlayer(owner);
        fromProfile.ifPresent(skin -> putPlayer(owner.getUniqueId(), owner.getName(), skin));
        return fromProfile;
    }

    private static Optional<ResolvedSkin> extractFromLivePlayer(Player owner) {
        try {
            return extractFromProfile(owner.getPlayerProfile());
        } catch (Throwable ignored) {
            return Optional.empty();
        }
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
        CacheEntry cached = playerCache.getIfPresent(playerId);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.ofNullable(cached.skin()));
        }
        return singleFlight(inFlightById, playerId, () -> {
            CacheEntry fresh = playerCache.getIfPresent(playerId);
            if (fresh != null) {
                return CompletableFuture.completedFuture(Optional.ofNullable(fresh.skin()));
            }
            Optional<ResolvedSkin> live = resolveMirror(playerId, playerName);
            if (live.isPresent()) {
                return CompletableFuture.completedFuture(live);
            }
            return loadProfile(() -> Bukkit.createProfile(playerId, playerName.isBlank() ? null : playerName))
                    .thenApply(skin -> {
                        if (skin.isPresent()) {
                            putPlayer(playerId, playerName, skin.get());
                        } else {
                            putNegative(playerCache, playerId);
                        }
                        return skin;
                    });
        });
    }

    public CompletableFuture<Optional<ResolvedSkin>> resolveByNameAsync(String skinName) {
        String input = skinName == null ? "" : stripNamePrefix(skinName.trim());
        if (input.isEmpty() || Bukkit.getServer() == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String key = nameKey(input);
        CacheEntry cached = namedCache.getIfPresent(key);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.ofNullable(cached.skin()));
        }
        Player online = Bukkit.getPlayerExact(input);
        if (online != null) {
            return resolvePlayerAsync(online.getUniqueId(), online.getName());
        }
        return singleFlight(inFlightByName, key, () -> {
            CacheEntry fresh = namedCache.getIfPresent(key);
            if (fresh != null) {
                return CompletableFuture.completedFuture(Optional.ofNullable(fresh.skin()));
            }
            return loadProfile(() -> Bukkit.createProfile(input)).thenApply(skin -> {
                if (skin.isPresent()) {
                    putNamed(key, skin.get());
                } else {
                    putNegative(namedCache, key);
                }
                return skin;
            });
        });
    }

    private static CompletableFuture<Optional<ResolvedSkin>> loadProfile(Supplier<PlayerProfile> createProfile) {
        if (Bukkit.getServer() == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        try {
            PlayerProfile profile = createProfile.get();
            profile.completeFromCache(true);
            var cached = extractFromProfile(profile);
            if (cached.isPresent()) {
                return CompletableFuture.completedFuture(cached);
            }
            return profile.update().handle((updated, error) ->
                    error == null && updated instanceof PlayerProfile paper
                            ? extractFromProfile(paper) : Optional.empty());
        } catch (RuntimeException error) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    }

    static <K, V> CompletableFuture<V> singleFlight(ConcurrentHashMap<K, CompletableFuture<V>> pending, K key,
                                                    Supplier<CompletableFuture<V>> load) {
        var result = new CompletableFuture<V>();
        var previous = pending.putIfAbsent(key, result);
        if (previous != null) {
            return previous.copy();
        }
        try {
            load.get().whenComplete((value, error) -> {
                pending.remove(key, result);
                if (error == null) {
                    result.complete(value);
                } else {
                    result.completeExceptionally(error);
                }
            });
        } catch (RuntimeException error) {
            pending.remove(key, result);
            result.completeExceptionally(error);
        }
        return result.copy();
    }

    public void clearCache() {
        playerCache.invalidateAll();
        namedCache.invalidateAll();
    }

    private static <K> Cache<K, CacheEntry> newSkinCache() {
        return Caffeine.newBuilder().maximumSize(DEFAULT_MAX_CACHE)
                .expireAfter(Expiry.<K, CacheEntry>writing((_, entry) -> entry.expiresAtMs() == 0
                        ? Duration.ofNanos(Long.MAX_VALUE)
                        : Duration.ofMillis(Math.max(0L, entry.expiresAtMs() - System.currentTimeMillis()))))
                .build();
    }

    private void putPlayer(UUID uuid, @Nullable String name, ResolvedSkin skin) {
        long exp = cacheTtlMs > 0L ? System.currentTimeMillis() + cacheTtlMs : 0L;
        playerCache.put(uuid, new CacheEntry(skin, exp));
        if (name != null && !name.isBlank()) {
            putNamed(name.trim().toLowerCase(Locale.ROOT), skin);
        }
    }

    private void putNamed(String key, ResolvedSkin skin) {
        long exp = cacheTtlMs > 0L ? System.currentTimeMillis() + cacheTtlMs : 0L;
        namedCache.put(key, new CacheEntry(skin, exp));
    }

    private <K> void putNegative(Cache<K, CacheEntry> map, K key) {
        long negTtl = this.negativeCacheTtlMs;
        if (negTtl <= 0L) {
            return;
        }
        map.asMap().putIfAbsent(key, new CacheEntry(null, System.currentTimeMillis() + negTtl));
    }

    private static String nameKey(String raw) {
        return stripNamePrefix(raw.trim()).toLowerCase(Locale.ROOT);
    }

    private static String stripNamePrefix(String raw) {
        if (raw.regionMatches(true, 0, "name:", 0, 5)) {
            return raw.substring(5).trim();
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

}
