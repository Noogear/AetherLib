package com.aether.packet;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Generic lock-free Netty {@code INTERACT_ENTITY} packet interceptor with O(1) virtual entity ID
 * lookup, per-(player, target) click debounce, and Folia {@link Player#getScheduler()} dispatch.
 *
 * @param <T> owner/target key type
 */
public final class PacketInteractionRouter<T> extends PacketListenerAbstract implements AutoCloseable {

    @FunctionalInterface
    public interface ClickHandler<T> {
        void onInteract(Player player, T targetId, boolean sneaking, WrapperPlayClientInteractEntity.InteractAction action);
    }

    private final Plugin plugin;
    private final ClickHandler<T> clickHandler;
    private final ConcurrentHashMap<Integer, T> entityToTarget = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<DebounceKey<T>, Long> lastClickNanos = new ConcurrentHashMap<>();
    private final AtomicInteger debounceTicks = new AtomicInteger(0);
    private volatile long debounceNanos;

    public PacketInteractionRouter(Plugin plugin, long debounceMs, ClickHandler<T> clickHandler) {
        super(PacketListenerPriority.NORMAL);
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.clickHandler = Objects.requireNonNull(clickHandler, "clickHandler");
        this.debounceNanos = Math.max(50L, debounceMs) * 1_000_000L;
    }

    public void setDebounceMs(long debounceMs) {
        this.debounceNanos = Math.max(50L, debounceMs) * 1_000_000L;
    }

    public void registerEntity(int entityId, T targetId) {
        entityToTarget.put(entityId, targetId);
    }

    public void registerAll(T targetId, int... entityIds) {
        for (int id : entityIds) {
            entityToTarget.put(id, targetId);
        }
    }

    public void unregisterEntity(int entityId) {
        entityToTarget.remove(entityId);
    }

    public void unregisterAll(int... entityIds) {
        for (int id : entityIds) {
            entityToTarget.remove(id);
        }
    }

    public void clearPlayerDebounce(UUID playerId) {
        lastClickNanos.keySet().removeIf(k -> k.playerId.equals(playerId));
    }

    public void clearAll() {
        entityToTarget.clear();
        lastClickNanos.clear();
    }

    @Override
    public void close() {
        clearAll();
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.getPacketType() != PacketType.Play.Client.INTERACT_ENTITY) {
            return;
        }
        WrapperPlayClientInteractEntity wrapper = new WrapperPlayClientInteractEntity(event);
        T targetId = entityToTarget.get(wrapper.getEntityId());
        if (targetId == null) {
            return;
        }

        event.setCancelled(true);

        Object playerObj = event.getPlayer();
        if (!(playerObj instanceof Player player)) {
            return;
        }

        UUID playerId = player.getUniqueId();
        long now = System.nanoTime();
        DebounceKey<T> key = new DebounceKey<>(playerId, targetId);
        Long prev = lastClickNanos.get(key);
        if (prev != null && (now - prev) < debounceNanos) {
            return;
        }
        lastClickNanos.put(key, now);

        if ((debounceTicks.incrementAndGet() & 255) == 0 && lastClickNanos.size() > 512) {
            long staleCutoff = now - Math.max(5_000_000_000L, debounceNanos * 4L);
            lastClickNanos.entrySet().removeIf(e -> e.getValue() < staleCutoff);
        }

        WrapperPlayClientInteractEntity.InteractAction action = wrapper.getAction();
        boolean sneaking = wrapper.isSneaking().orElse(false);

        if (Bukkit.getServer() != null && plugin.isEnabled()) {
            player.getScheduler().run(plugin, ignored -> {
                if (player.isOnline()) {
                    clickHandler.onInteract(player, targetId, sneaking, action);
                }
            }, null);
        }
    }

    private record DebounceKey<T>(UUID playerId, T targetId) {
    }
}
