package com.aether.economy;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Shared {@link AetherServiceHub}-managed listener broadcasting {@link TreasurySpaceFreedEvent}
 * to machine retry queues (e.g. AetherChests, AetherMinions) with automatic plugin-scope cleanup
 * and zero hard/soft coupling to any specific treasury provider plugin name.
 */
public final class TreasurySpaceNotifier implements Listener, AutoCloseable {

    private final CopyOnWriteArrayList<Consumer<UUID>> listeners = new CopyOnWriteArrayList<>();

    private TreasurySpaceNotifier(Plugin host) {
        if (Bukkit.getServer() != null) {
            host.getServer().getPluginManager().registerEvents(this, host);
        }
    }

    public static AutoCloseable onSpaceFreed(Plugin owner, Consumer<UUID> listener) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(listener, "listener");
        var hub = AetherServiceHub.forPlugin(owner);
        var shared = hub.engine(TreasurySpaceNotifier.class, TreasurySpaceNotifier::new);
        shared.listeners.add(listener);
        return hub.track(owner, () -> shared.listeners.remove(listener));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTreasurySpaceFreed(TreasurySpaceFreedEvent event) {
        UUID treasuryId = event.treasuryId();
        for (Consumer<UUID> listener : listeners) {
            try {
                listener.accept(treasuryId);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void close() {
        listeners.clear();
        HandlerList.unregisterAll(this);
    }
}
