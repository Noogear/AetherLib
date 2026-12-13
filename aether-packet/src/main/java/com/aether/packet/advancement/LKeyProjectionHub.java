package com.aether.packet.advancement;

import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.scheduler.AetherScheduler;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class LKeyProjectionHub implements Listener, AutoCloseable {
    private static final String DEFAULT_ID = "default";
    private static final long JOIN_SYNC_DELAY_TICKS = 2L;

    private record ProviderKey(Plugin owner, String id) {}

    private final Plugin host;
    private final AetherServiceHub hub;
    private final PacketAdvancementService packets;
    private final AetherScheduler scheduler;
    private final ConcurrentHashMap<ProviderKey, ProjectionProvider> providers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<String>> projected = new ConcurrentHashMap<>();

    public static LKeyProjectionHub sharedOrLocal(Plugin owner) {
        var hub = AetherServiceHub.forPlugin(owner);
        return hub.engine(LKeyProjectionHub.class, host -> new LKeyProjectionHub(host, hub));
    }

    private LKeyProjectionHub(Plugin host, AetherServiceHub hub) {
        this.host = host;
        this.hub = hub;
        packets = PacketAdvancementService.sharedOrLocal(host);
        scheduler = new AetherScheduler(host);
        host.getServer().getPluginManager().registerEvents(this, host);
    }

    public AutoCloseable register(Plugin owner, ProjectionProvider provider) {
        return register(owner, DEFAULT_ID, provider);
    }

    public AutoCloseable register(Plugin owner, String id, ProjectionProvider provider) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(provider, "provider");
        String normalizedId = id.trim();
        if (normalizedId.isEmpty()) {
            throw new IllegalArgumentException("Projection id must not be blank");
        }
        var key = new ProviderKey(owner, normalizedId);
        if (providers.putIfAbsent(key, provider) != null) {
            throw new IllegalArgumentException("Projection '" + normalizedId + "' is already registered by " + owner.getName());
        }
        AutoCloseable handle = new AutoCloseable() {
            @Override
            public void close() {
                hub.forget(owner, this);
                if (providers.remove(key, provider) && host.isEnabled()) {
                    scheduler.runGlobal(() -> host.getServer().getOnlinePlayers().forEach(player ->
                            scheduler.runForEntity(player, () -> sync(player, false), null)));
                }
            }
        };
        try {
            return hub.track(owner, handle);
        } catch (RuntimeException error) {
            providers.remove(key, provider);
            throw error;
        }
    }

    /** Call on the player's entity thread. */
    public void sync(Player player, boolean toast) {
        UUID id = player.getUniqueId();
        if (providers.isEmpty() && !projected.containsKey(id)) return;
        Set<String> current = new HashSet<>();
        for (var provider : providers.values()) {
            for (var tab : provider.project(player)) {
                if (!current.add(tab.namespace())) {
                    host.getSLF4JLogger().warn("Duplicate advancement projection namespace {}", tab.namespace());
                    continue;
                }
                packets.syncNamespace(player, tab.namespace(), tab.nodes(), toast);
            }
        }
        Set<String> old = current.isEmpty() ? projected.remove(id) : projected.put(id, Set.copyOf(current));
        if (old != null) {
            for (String namespace : old) {
                if (!current.contains(namespace)) packets.clearNamespace(player, namespace);
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (providers.isEmpty() || !host.isEnabled()) return;
        Player player = event.getPlayer();
        scheduler.runForEntityLater(player, () -> {
            if (player.isOnline()) {
                sync(player, false);
            }
        }, null, JOIN_SYNC_DELAY_TICKS);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var id = event.getPlayer().getUniqueId();
        projected.remove(id);
        packets.clearPlayer(id);
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        providers.clear();
        projected.clear();
    }
}
