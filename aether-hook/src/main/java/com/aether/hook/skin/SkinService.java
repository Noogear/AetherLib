package com.aether.hook.skin;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Shared asynchronous skin resolver combining Paper {@link PlayerProfile}, PacketEvents {@link User},
 * and optional {@link SkinsRestorerBridge}, powering virtual player entities and skull heads.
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
        return Optional.ofNullable(playerCache.get(playerId));
    }

    public Optional<ResolvedSkin> getCachedNamed(@Nullable String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(namedCache.get(identifier.trim().toLowerCase(Locale.ROOT)));
    }

    public Optional<ResolvedSkin> resolveMirror(@Nullable Player owner) {
        if (owner == null) {
            return Optional.empty();
        }
        return resolveMirror(owner.getUniqueId(), owner.getName());
    }

    public Optional<ResolvedSkin> resolveMirror(UUID ownerId, @Nullable String ownerName) {
        ResolvedSkin cached = playerCache.get(ownerId);
        if (cached != null) {
            return Optional.of(cached);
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
        try {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(owner);
            if (user != null && user.getProfile() != null) {
                for (TextureProperty prop : user.getProfile().getTextureProperties()) {
                    if ("textures".equals(prop.getName()) && prop.getValue() != null && !prop.getValue().isBlank()) {
                        ResolvedSkin resolved = new ResolvedSkin(prop.getValue(), prop.getSignature());
                        putPlayer(uuid, owner.getName(), resolved);
                        return Optional.of(resolved);
                    }
                }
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
        ResolvedSkin cached = playerCache.get(playerId);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.of(cached));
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
                        resolved.ifPresent(s -> putPlayer(playerId, playerName, s));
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
            ResolvedSkin rechecked = namedCache.get(key);
            if (rechecked != null) {
                return Optional.of(rechecked);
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
                        resolved.ifPresent(s -> putNamed(key, s));
                        return resolved;
                    }
                } catch (Throwable ignored) {
                }
            }
            return Optional.empty();
        }, ioExecutor);
    }

    public UserProfile buildUserProfile(UUID entityUuid, @Nullable ResolvedSkin skin) {
        List<TextureProperty> props = skin != null
                ? List.of(skin.toTextureProperty())
                : List.of();
        return new UserProfile(entityUuid, "", props);
    }

    public void clearCache() {
        playerCache.clear();
        namedCache.clear();
    }

    private void putPlayer(UUID uuid, @Nullable String name, ResolvedSkin skin) {
        evictIfNeeded(playerCache);
        playerCache.put(uuid, skin);
        if (name != null && !name.isBlank()) {
            putNamed(name.trim().toLowerCase(Locale.ROOT), skin);
        }
    }

    private void putNamed(String key, ResolvedSkin skin) {
        evictIfNeeded(namedCache);
        namedCache.put(key, skin);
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

    private static void evictIfNeeded(ConcurrentHashMap<?, ?> map) {
        if (map.size() >= MAX_CACHE) {
            map.clear();
        }
    }
}
