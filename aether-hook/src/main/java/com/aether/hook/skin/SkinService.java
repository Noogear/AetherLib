package com.aether.hook.skin;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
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
 * Asynchronous skin resolver combining Paper {@link PlayerProfile} textures and optional
 * {@link SkinsRestorerBridge}, powering virtual player entities and GUI skull heads.
 */
public final class SkinService {

    public record ResolvedSkin(String value, @Nullable String signature) {
        public TextureProperty toTextureProperty() {
            return new TextureProperty("textures", value, signature);
        }

        public PlayerProfile toBukkitProfile(UUID uuid, String name) {
            PlayerProfile profile = Bukkit.createProfile(uuid, name);
            profile.setProperty(new ProfileProperty("textures", value, signature));
            return profile;
        }
    }

    private static final int MAX_CACHE = 1024;

    private final SkinsRestorerBridge skinsRestorer;
    private final Executor ioExecutor;
    private final ConcurrentHashMap<UUID, ResolvedSkin> playerCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ResolvedSkin> namedCache = new ConcurrentHashMap<>();

    public SkinService(SkinsRestorerBridge skinsRestorer, Executor ioExecutor) {
        this.skinsRestorer = Objects.requireNonNull(skinsRestorer, "skinsRestorer");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
    }

    public void cachePlayerTextures(@Nullable Player player) {
        if (player == null) {
            return;
        }
        extractFromProfile(player.getPlayerProfile()).ifPresent(skin -> {
            evictIfNeeded(playerCache);
            playerCache.put(player.getUniqueId(), skin);
            evictIfNeeded(namedCache);
            namedCache.put(player.getName().toLowerCase(Locale.ROOT), skin);
        });
    }

    public void invalidatePlayer(UUID playerId) {
        if (playerId != null) {
            playerCache.remove(playerId);
        }
    }

    public Optional<ResolvedSkin> getCachedPlayer(UUID playerId) {
        return Optional.ofNullable(playerCache.get(playerId));
    }

    public CompletableFuture<Optional<ResolvedSkin>> resolvePlayerAsync(UUID playerId, String playerName) {
        ResolvedSkin cached = playerCache.get(playerId);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.of(cached));
        }
        return CompletableFuture.supplyAsync(() -> {
            Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.getPlayerSkin(playerId, playerName);
            if (sr.isPresent()) {
                ResolvedSkin skin = new ResolvedSkin(sr.get().value(), sr.get().signature());
                evictIfNeeded(playerCache);
                playerCache.put(playerId, skin);
                return Optional.of(skin);
            }
            if (Bukkit.getServer() != null) {
                try {
                    PlayerProfile profile = Bukkit.createProfile(playerId, playerName);
                    if (profile.complete(true)) {
                        Optional<ResolvedSkin> resolved = extractFromProfile(profile);
                        resolved.ifPresent(s -> {
                            evictIfNeeded(playerCache);
                            playerCache.put(playerId, s);
                        });
                        return resolved;
                    }
                } catch (Throwable ignored) {
                }
            }
            return Optional.empty();
        }, ioExecutor);
    }

    public CompletableFuture<Optional<ResolvedSkin>> resolveByNameAsync(String skinNameOrUrl) {
        if (skinNameOrUrl == null || skinNameOrUrl.isBlank()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String key = skinNameOrUrl.trim().toLowerCase(Locale.ROOT);
        ResolvedSkin cached = namedCache.get(key);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.of(cached));
        }
        return CompletableFuture.supplyAsync(() -> {
            Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.findOrCreateSkin(skinNameOrUrl.trim());
            if (sr.isPresent()) {
                ResolvedSkin skin = new ResolvedSkin(sr.get().value(), sr.get().signature());
                evictIfNeeded(namedCache);
                namedCache.put(key, skin);
                return Optional.of(skin);
            }
            if (Bukkit.getServer() != null) {
                try {
                    PlayerProfile profile = Bukkit.createProfile(skinNameOrUrl.trim());
                    if (profile.complete(true)) {
                        Optional<ResolvedSkin> resolved = extractFromProfile(profile);
                        resolved.ifPresent(s -> {
                            evictIfNeeded(namedCache);
                            namedCache.put(key, s);
                        });
                        return resolved;
                    }
                } catch (Throwable ignored) {
                }
            }
            return Optional.empty();
        }, ioExecutor);
    }

    public void clearCache() {
        playerCache.clear();
        namedCache.clear();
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

    private static void evictIfNeeded(ConcurrentHashMap<?, ?> map) {
        if (map.size() >= MAX_CACHE) {
            map.clear();
        }
    }
}
