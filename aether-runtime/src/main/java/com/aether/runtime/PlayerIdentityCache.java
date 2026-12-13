package com.aether.runtime;

import com.aether.runtime.hub.AetherServiceHub;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Bounded, lock-free UUID <-> player-name cache eliminating hot-path {@code Bukkit.getOfflinePlayer(UUID)}
 * disk/profile lookups across all Aether plugins.
 */
public final class PlayerIdentityCache implements Listener, AutoCloseable {

    private static final int DEFAULT_MAX_ENTRIES = 16_384;

    private final Cache<UUID, String> uuidToName;
    private final Cache<String, UUID> nameToUuid;
    private final Cache<UUID, OfflinePlayer> offlinePlayers;

    public PlayerIdentityCache() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public PlayerIdentityCache(int maxEntries) {
        int cap = Math.max(256, maxEntries);
        this.uuidToName = Caffeine.newBuilder().maximumSize(cap).build();
        this.nameToUuid = Caffeine.newBuilder().maximumSize(cap).build();
        this.offlinePlayers = Caffeine.newBuilder().maximumSize(cap).build();
    }

    public static PlayerIdentityCache sharedOrLocal(Plugin owner) {
        if (Bukkit.getServer() != null && Bukkit.getServicesManager() != null) {
            return AetherServiceHub.forPlugin(owner).engine(PlayerIdentityCache.class, host -> {
                var cache = new PlayerIdentityCache();
                if (host != null && host.getServer() != null && host.getServer().getPluginManager() != null) {
                    host.getServer().getPluginManager().registerEvents(cache, host);
                    for (Player online : Bukkit.getOnlinePlayers()) {
                        cache.record(online.getUniqueId(), online.getName());
                    }
                }
                return cache;
            });
        }
        return new PlayerIdentityCache();
    }

    public void record(UUID uuid, @Nullable String name) {
        if (uuid == null || name == null || name.isBlank()) return;
        uuidToName.put(uuid, name);
        nameToUuid.put(name.toLowerCase(Locale.ROOT), uuid);
    }

    public Optional<String> findName(@Nullable UUID uuid) {
        if (uuid == null) return Optional.empty();
        if (Bukkit.getServer() != null) {
            Player online = Bukkit.getPlayer(uuid);
            if (online != null) {
                String name = online.getName();
                record(uuid, name);
                return Optional.of(name);
            }
        }
        return Optional.ofNullable(uuidToName.getIfPresent(uuid));
    }

    public String nameOrShortUuid(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        return findName(uuid).orElseGet(() -> uuid.toString().substring(0, 8));
    }

    public Optional<UUID> findUuid(@Nullable String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        if (Bukkit.getServer() != null) {
            Player online = Bukkit.getPlayerExact(name);
            if (online != null) {
                record(online.getUniqueId(), online.getName());
                return Optional.of(online.getUniqueId());
            }
        }
        return Optional.ofNullable(nameToUuid.getIfPresent(name.toLowerCase(Locale.ROOT)));
    }

    /**
     * Returns a bounded-cached {@link OfflinePlayer} handle for Bukkit APIs requiring an
     * {@code OfflinePlayer} reference (e.g. skull profiles or PlaceholderAPI), avoiding repeated
     * main-thread {@code Bukkit.getOfflinePlayer(UUID)} lookups.
     */
    public @Nullable OfflinePlayer cachedOfflinePlayer(@Nullable UUID uuid) {
        if (uuid == null || Bukkit.getServer() == null) return null;
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            record(uuid, online.getName());
            offlinePlayers.put(uuid, online);
            return online;
        }
        return offlinePlayers.get(uuid, Bukkit::getOfflinePlayer);
    }

    public static @Nullable OfflinePlayer cachedOfflinePlayer(@Nullable Plugin owner, @Nullable UUID uuid) {
        if (uuid == null || Bukkit.getServer() == null) return null;
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) return online;
        if (Bukkit.getServicesManager() == null) return null;
        if (owner != null) {
            return sharedOrLocal(owner).cachedOfflinePlayer(uuid);
        }
        AetherServiceHub hub = AetherServiceHub.shared();
        if (hub != null) {
            PlayerIdentityCache cache = hub.findEngine(PlayerIdentityCache.class);
            if (cache != null) return cache.cachedOfflinePlayer(uuid);
        }
        return null;
    }

    public long estimatedSize() {
        return uuidToName.estimatedSize();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        record(p.getUniqueId(), p.getName());
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        uuidToName.invalidateAll();
        nameToUuid.invalidateAll();
        offlinePlayers.invalidateAll();
    }
}
