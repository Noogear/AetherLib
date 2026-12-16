package com.aether.packet.hud;

import com.aether.hook.hud.ExternalHudDetector;
import com.aether.packet.AetherNettyIngress;
import com.aether.runtime.hub.AetherServiceHub;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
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

    private static final long KEEPALIVE_NANOS = 1_500_000_000L;

    private static final class DeliveryState {
        final String channelId;
        final Component content;
        final long deliveredAtNanos;

        DeliveryState(String channelId, Component content, long deliveredAtNanos) {
            this.channelId = channelId;
            this.content = content;
            this.deliveredAtNanos = deliveredAtNanos;
        }
    }

    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, Slot>> playerSlots = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, DeliveryState> delivered = new ConcurrentHashMap<>();
    private final boolean externalHudDetected;

    private HudArbitrator(boolean externalHudDetected) {
        this.externalHudDetected = externalHudDetected;
    }

    public static HudArbitrator sharedOrLocal(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(HudArbitrator.class, host -> {
            var hub = new HudArbitrator(ExternalHudDetector.isExternalHudPresent());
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
        UUID playerId = player.getUniqueId();
        var slots = playerSlots.computeIfAbsent(playerId, _ -> new ConcurrentHashMap<>());
        slots.put(channelId, new Slot(channelId, priority, content, expires));
        Slot winner = selectWinner(slots, now);
        if (winner == null) return;
        DeliveryState last = delivered.get(playerId);
        boolean winnerChanged = last == null || !winner.channelId().equals(last.channelId);
        boolean contentChanged = last == null || !Objects.equals(winner.content(), last.content);
        boolean keepaliveDue = last != null
                && winner.channelId().equals(channelId)
                && now - last.deliveredAtNanos >= KEEPALIVE_NANOS;
        if (!winnerChanged && !contentChanged && !keepaliveDue) {
            return;
        }
        deliver(player, playerId, winner.content());
        delivered.put(playerId, new DeliveryState(winner.channelId(), winner.content(), now));
    }

    private void deliver(Player player, UUID playerId, Component content) {
        if (!externalHudDetected) {
            try {
                User user = AetherNettyIngress.user(playerId);
                if (user != null) {
                    user.sendPacketSilently(new WrapperPlayServerActionBar(content));
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        player.sendActionBar(content);
    }

    public void clear(UUID playerId, String channelId) {
        var slots = playerSlots.get(playerId);
        if (slots != null) {
            slots.remove(channelId);
            if (slots.isEmpty()) playerSlots.remove(playerId, slots);
        }
        DeliveryState last = delivered.get(playerId);
        if (last != null && last.channelId.equals(channelId)) {
            delivered.remove(playerId, last);
        }
    }

    /** Clears {@code channelId} and immediately re-delivers the next winning slot or an empty bar. */
    public void clearAndRefresh(Player player, String channelId) {
        Objects.requireNonNull(player, "player");
        UUID playerId = player.getUniqueId();
        clear(playerId, channelId);
        long now = System.nanoTime();
        var slots = playerSlots.get(playerId);
        Slot remaining = slots == null ? null : selectWinner(slots, now);
        if (remaining != null) {
            deliver(player, playerId, remaining.content());
            delivered.put(playerId, new DeliveryState(remaining.channelId(), remaining.content(), now));
        } else {
            deliver(player, playerId, Component.empty());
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
        UUID id = event.getPlayer().getUniqueId();
        playerSlots.remove(id);
        delivered.remove(id);
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        playerSlots.clear();
        delivered.clear();
    }
}
