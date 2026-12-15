package com.aether.packet;

import com.aether.runtime.hub.AetherServiceHub;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * Generic lock-free Netty {@code INTERACT_ENTITY} packet interceptor with O(1) virtual entity ID
 * lookup, per-(player, target) click debounce, and Folia {@link Player#getScheduler()} dispatch.
 *
 * @param <T> owner/target key type
 */
public final class PacketInteractionRouter<T> implements AutoCloseable {

    @FunctionalInterface
    public interface ClickHandler<T> {
        void onInteract(Player player, T targetId, boolean sneaking, WrapperPlayClientInteractEntity.InteractAction action);
    }

    private final @Nullable Plugin plugin;
    private final ClickHandler<T> clickHandler;
    private final ConcurrentHashMap<Integer, T> entityToTarget = new ConcurrentHashMap<>();
    private final Cache<DebounceKey<T>, Long> lastClickNanos = Caffeine.newBuilder()
            .maximumSize(4_096).expireAfterWrite(Duration.ofSeconds(10)).build();
    private volatile long debounceNanos;
    private final AtomicLong debounceWindowMs = new AtomicLong(200L);
    private final Cache<EntityDebounceKey, Long> entityDebounceMap = Caffeine.newBuilder()
            .maximumSize(4_096).expireAfterWrite(Duration.ofSeconds(10)).build();
    private @Nullable AetherServiceHub hub;
    private @Nullable AetherNettyIngress shared;
    private volatile boolean closed;
    private volatile @Nullable BiConsumer<UUID, Integer> ownerPulseSink;

    public PacketInteractionRouter(@Nullable Plugin plugin, long debounceMs, ClickHandler<T> clickHandler) {
        this.plugin = plugin;
        this.clickHandler = Objects.requireNonNull(clickHandler, "clickHandler");
        this.debounceNanos = Math.max(50L, debounceMs) * 1_000_000L;
        this.debounceWindowMs.set(Math.max(0L, debounceMs));
    }

    public static <T> PacketInteractionRouter<T> sharedOrLocal(@Nullable Plugin owner, long debounceMs,
                                                             ClickHandler<T> handler) {
        var router = new PacketInteractionRouter<>(owner, debounceMs, handler);
        if (owner != null) {
            router.hub = AetherServiceHub.forPlugin(owner);
            AetherNettyIngress.installBootstrap(owner);
            router.shared = AetherNettyIngress.sharedOrLocal(owner);
            router.shared.add(router);
            router.hub.track(owner, router);
        }
        return router;
    }

    public void setOwnerPulseSink(@Nullable BiConsumer<UUID, Integer> sink) {
        this.ownerPulseSink = sink;
        var ingress = shared;
        if (ingress != null && !closed) {
            ingress.setPulseEnabled(this, sink != null);
        }
    }

    boolean hasOwnerPulseSink() {
        return ownerPulseSink != null;
    }

    public void setDebounceWindowMs(long debounceMs) {
        setDebounceMs(debounceMs);
    }

    public boolean isDebounced(UUID actorUuid, int entityId, long nowMs) {
        long window = debounceWindowMs.get();
        if (window <= 0L) {
            return false;
        }
        EntityDebounceKey key = new EntityDebounceKey(actorUuid, entityId);
        Long previous = entityDebounceMap.getIfPresent(key);
        if (previous != null && (nowMs - previous) < window) {
            return true;
        }
        entityDebounceMap.put(key, nowMs);
        return false;
    }

    void dispatchAnimationPulse(@Nullable UUID playerId) {
        BiConsumer<UUID, Integer> sink = ownerPulseSink;
        if (!closed && sink != null && playerId != null) {
            sink.accept(playerId, 1);
        }
    }

    public void setDebounceMs(long debounceMs) {
        this.debounceNanos = Math.max(50L, debounceMs) * 1_000_000L;
        this.debounceWindowMs.set(Math.max(0L, debounceMs));
    }

    public synchronized void registerEntity(int entityId, T targetId) {
        if (closed) {
            return;
        }
        entityToTarget.put(entityId, targetId);
        if (shared != null && !shared.register(entityId, this)) {
            entityToTarget.remove(entityId, targetId);
            throw new IllegalArgumentException("Duplicate virtual entity ID " + entityId);
        }
    }

    public synchronized void registerAll(T targetId, int... entityIds) {
        if (closed || entityIds == null || entityIds.length == 0) {
            return;
        }
        for (int id : entityIds) {
            entityToTarget.put(id, targetId);
        }
        if (shared != null) {
            try {
                shared.registerAll(entityIds, this);
            } catch (RuntimeException error) {
                for (int id : entityIds) {
                    entityToTarget.remove(id, targetId);
                }
                throw error;
            }
        }
    }

    public synchronized void unregisterEntity(int entityId) {
        entityToTarget.remove(entityId);
        if (shared != null) {
            shared.unregister(entityId, this);
        }
    }

    public @Nullable T lookup(int entityId) {
        return entityToTarget.get(entityId);
    }

    public int registeredEntityCount() {
        return entityToTarget.size();
    }

    public synchronized void unregisterAll(int... entityIds) {
        if (entityIds == null || entityIds.length == 0) {
            return;
        }
        for (int id : entityIds) {
            entityToTarget.remove(id);
        }
        if (shared != null) {
            shared.unregisterAll(entityIds, this);
        }
    }

    public void clearPlayerDebounce(UUID playerId) {
        lastClickNanos.asMap().keySet().removeIf(k -> k.playerId.equals(playerId));
    }

    public synchronized void clearAll() {
        if (shared != null && !entityToTarget.isEmpty()) {
            shared.unregisterAll(entityToTarget.keySet(), this);
        }
        entityToTarget.clear();
        entityDebounceMap.invalidateAll();
        lastClickNanos.invalidateAll();
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            clearAll();
            if (shared != null) {
                shared.remove(this);
            }
            ownerPulseSink = null;
        }
        if (hub != null) {
            hub.forget(plugin, this);
        }
    }

    void dispatchInteraction(PacketReceiveEvent event, WrapperPlayClientInteractEntity wrapper) {
        if (closed) {
            return;
        }
        T targetId = entityToTarget.get(wrapper.getEntityId());
        if (targetId == null) {
            return;
        }

        event.setCancelled(true);

        UUID playerId = event.getUser().getUUID();
        var ingress = shared;
        if (playerId == null || ingress == null || plugin == null) return;
        var action = wrapper.getAction();
        boolean sneaking = wrapper.isSneaking().orElse(false);
        ingress.execute(playerId, () -> dispatchOnShard(playerId, targetId, sneaking, action));
    }

    private void dispatchOnShard(UUID playerId, T targetId, boolean sneaking,
                                 WrapperPlayClientInteractEntity.InteractAction action) {
        if (closed || !plugin.isEnabled()) return;
        long now = System.nanoTime();
        var key = new DebounceKey<>(playerId, targetId);
        Long prev = lastClickNanos.getIfPresent(key);
        if (prev != null && now - prev < debounceNanos) return;
        lastClickNanos.put(key, now);
        shared.runOnPlayer(plugin, playerId, player -> {
            if (!closed && player.isOnline()) clickHandler.onInteract(player, targetId, sneaking, action);
        });
    }

    private record DebounceKey<T>(UUID playerId, T targetId) {
    }

    private record EntityDebounceKey(UUID playerUuid, int entityId) {
    }
}
