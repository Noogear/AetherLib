package com.aether.hologram;

import com.aether.packet.EntityIdAllocator;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PaperChunkVisibilityBridge;
import com.aether.runtime.scheduler.ScopedScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Unified hologram lifecycle &amp; viewer controller separating static holograms (0 per-tick work)
 * from dynamic holograms refreshed on a configurable interval via {@link ScopedScheduler}.
 */
public final class HologramViewController implements AutoCloseable {

    private final HologramManager manager;
    private final ConcurrentHashMap<String, Consumer<AetherHologram>> dynamicUpdaters = new ConcurrentHashMap<>();
    private volatile @Nullable PaperChunkVisibilityBridge.Handle visibilityHandle;
    private volatile @Nullable ScopedScheduler scheduler;
    private volatile @Nullable ScheduledTask dynamicTask;

    public HologramViewController() {
        this(new HologramManager());
    }

    public HologramViewController(EntityIdAllocator allocator, PacketDispatcher dispatcher) {
        this(new HologramManager(allocator, dispatcher));
    }

    public HologramViewController(HologramManager manager) {
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    public HologramManager manager() {
        return manager;
    }

    public void start(Plugin owner, PaperChunkVisibilityBridge bridge, long dynamicRefreshTicks) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(bridge, "bridge");
        this.visibilityHandle = manager.attach(owner, bridge);
        if (dynamicRefreshTicks > 0L) {
            long periodMs = Math.max(50L, dynamicRefreshTicks * 50L);
            this.scheduler = new ScopedScheduler(owner);
            this.dynamicTask = scheduler.runAsyncTimer(_ -> tickDynamic(), periodMs, periodMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    public void registerStatic(AetherHologram hologram) {
        dynamicUpdaters.remove(hologram.id());
        manager.register(hologram);
    }

    public void registerDynamic(AetherHologram hologram, Consumer<AetherHologram> updater) {
        Objects.requireNonNull(updater, "updater");
        manager.register(hologram);
        dynamicUpdaters.put(hologram.id(), updater);
    }

    public void unregister(String id) {
        dynamicUpdaters.remove(id);
        manager.unregister(id);
    }

    public void unregisterByPrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) return;
        dynamicUpdaters.keySet().removeIf(id -> id.startsWith(prefix));
        manager.unregisterByPrefix(prefix);
    }

    public void removePlayer(UUID playerId) {
        manager.removePlayer(playerId);
    }

    public Collection<AetherHologram> all() {
        return manager.all();
    }

    public int size() {
        return manager.size();
    }

    public int dynamicCount() {
        return dynamicUpdaters.size();
    }

    private void tickDynamic() {
        if (dynamicUpdaters.isEmpty()) return;
        dynamicUpdaters.forEach((id, updater) -> {
            AetherHologram holo = manager.get(id);
            if (holo == null) {
                dynamicUpdaters.remove(id, updater);
                return;
            }
            if (holo.viewerUsers.isEmpty()) {
                return;
            }
            try {
                updater.accept(holo);
            } catch (Throwable ignored) {
            }
        });
    }

    @Override
    public void close() {
        dynamicUpdaters.clear();
        ScheduledTask task = dynamicTask;
        dynamicTask = null;
        if (task != null) task.cancel();
        ScopedScheduler sched = scheduler;
        scheduler = null;
        if (sched != null) sched.close();
        PaperChunkVisibilityBridge.Handle handle = visibilityHandle;
        visibilityHandle = null;
        if (handle != null) {
            try {
                handle.close();
            } catch (Exception ignored) {
            }
        }
        manager.clear();
    }
}
