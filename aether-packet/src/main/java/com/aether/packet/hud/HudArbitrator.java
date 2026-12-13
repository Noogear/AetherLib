package com.aether.packet.hud;

import com.aether.runtime.hub.AetherServiceHub;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ecosystem-wide ActionBar priority arbitrator preventing multiple Aether plugins
 * (Weave, Quests, Pets, Sky) from stomping each other's ActionBar frames, with automatic
 * external HUD manager detection (CustomNameplates / BetterHud).
 */
public final class HudArbitrator implements Listener, AutoCloseable {

    public enum ChannelPriority {
        AMBIENT(0),
        PROGRESS(10),
        STATUS(20),
        TRANSIENT(30),
        CRITICAL(40);

        final int weight;
        ChannelPriority(int weight) { this.weight = weight; }
    }

    public record Slot(String channelId, ChannelPriority priority, Component content, long expiresAtNanos) {}

    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, Slot>> playerSlots = new ConcurrentHashMap<>();
    private final boolean externalHudDetected;

    private HudArbitrator(boolean externalHudDetected) {
        this.externalHudDetected = externalHudDetected;
    }

    public static HudArbitrator sharedOrLocal(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(HudArbitrator.class, host -> {
            boolean external = false;
            if (Bukkit.getServer() != null) {
                var pm = Bukkit.getPluginManager();
                external = pm.getPlugin("CustomNameplates") != null || pm.getPlugin("BetterHud") != null;
            }
            var hub = new HudArbitrator(external);
            if (Bukkit.getServer() != null && host != null) {
                Bukkit.getPluginManager().registerEvents(hub, host);
            }
            return hub;
        });
    }

    public boolean isExternalHudManaged() {
        return externalHudDetected;
    }

    /**
     * Publishes a prioritized ActionBar frame on a named channel and immediately delivers the
     * highest-priority active frame to the player via standard Paper {@code sendActionBar}
     * (compatible with CustomNameplates interception).
     */
    public void publish(Player player, String channelId, ChannelPriority priority, Component content, long ttlMillis) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(channelId, "channelId");
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(content, "content");
        long now = System.nanoTime();
        long expires = now + Math.max(100L, ttlMillis) * 1_000_000L;
        var slots = playerSlots.computeIfAbsent(player.getUniqueId(), _ -> new ConcurrentHashMap<>());
        slots.put(channelId, new Slot(channelId, priority, content, expires));
        Slot winner = selectWinner(slots, now);
        if (winner != null) {
            player.sendActionBar(winner.content());
        }
    }

    public void clear(UUID playerId, String channelId) {
        var slots = playerSlots.get(playerId);
        if (slots != null) {
            slots.remove(channelId);
            if (slots.isEmpty()) playerSlots.remove(playerId, slots);
        }
    }

    public @Nullable Slot activeSlot(UUID playerId) {
        var slots = playerSlots.get(playerId);
        return slots == null ? null : selectWinner(slots, System.nanoTime());
    }

    private static @Nullable Slot selectWinner(ConcurrentHashMap<String, Slot> slots, long now) {
        Slot best = null;
        for (var entry : slots.entrySet()) {
            Slot s = entry.getValue();
            if (s.expiresAtNanos() <= now) {
                slots.remove(entry.getKey(), s);
                continue;
            }
            if (best == null || s.priority().weight > best.priority().weight
                    || (s.priority().weight == best.priority().weight && s.expiresAtNanos() > best.expiresAtNanos())) {
                best = s;
            }
        }
        return best;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        playerSlots.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        playerSlots.clear();
    }
}
