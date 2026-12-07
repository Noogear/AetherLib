package com.aether.item;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public final class CustomContentReloadBridge implements Listener, AutoCloseable {
    private static final Map<String, String> EVENTS = Map.of(
            "CraftEngine", "net.momirealms.craftengine.bukkit.api.event.CraftEngineReloadEvent",
            "ItemsAdder", "dev.lone.itemsadder.api.Events.ItemsAdderLoadDataEvent",
            "Nexo", "com.nexomc.nexo.api.events.NexoItemsLoadedEvent",
            "Oraxen", "io.th0rgal.oraxen.api.events.OraxenItemsLoadedEvent");

    private final Plugin owner;
    public interface Handle extends AutoCloseable {
        @Override void close();
    }

    private record Subscription(Plugin owner, Consumer<String> callback) {}
    private final CopyOnWriteArrayList<Subscription> subscribers = new CopyOnWriteArrayList<>();
    private final Map<Plugin, Listener> listeners = new HashMap<>();
    private volatile boolean closed;

    private CustomContentReloadBridge(Plugin owner) {
        this.owner = owner;
        var manager = owner.getServer().getPluginManager();
        manager.registerEvents(this, owner);
        for (String name : EVENTS.keySet()) {
            Plugin plugin = manager.getPlugin(name);
            if (plugin != null && plugin.isEnabled()) {
                hook(plugin);
            }
        }
    }

    public static Handle attach(Plugin owner) {
        return attach(owner, provider -> {});
    }

    public static Handle attach(Plugin owner, Consumer<String> onReload) {
        var hub = AetherServiceHub.forPlugin(owner);
        var shared = hub.engine(CustomContentReloadBridge.class, CustomContentReloadBridge::new);
        var subscription = new Subscription(owner, onReload);
        shared.subscribers.add(subscription);
        return hub.track(owner, new Handle() {
            @Override
            public void close() {
                shared.subscribers.remove(subscription);
                hub.forget(owner, this);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEnable(PluginEnableEvent event) {
        Plugin provider = event.getPlugin();
        if (EVENTS.containsKey(provider.getName())) {
            hook(provider);
            invalidate(provider.getName());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDisable(PluginDisableEvent event) {
        Plugin provider = event.getPlugin();
        if (provider == owner) {
            close();
        } else if (EVENTS.containsKey(provider.getName())) {
            Listener listener;
            synchronized (listeners) {
                listener = listeners.remove(provider);
            }
            if (listener != null) HandlerList.unregisterAll(listener);
            invalidate(provider.getName());
        }
    }

    private void hook(Plugin provider) {
        synchronized (listeners) {
            if (closed || listeners.containsKey(provider)) {
                return;
            }
            try {
                Class<? extends Event> eventClass = Class.forName(EVENTS.get(provider.getName()), false,
                        provider.getClass().getClassLoader()).asSubclass(Event.class);
                Listener listener = new Listener() { };
                owner.getServer().getPluginManager().registerEvent(eventClass, listener, EventPriority.MONITOR,
                        (ignored, event) -> invalidate(provider.getName()), owner, true);
                listeners.put(provider, listener);
            } catch (ReflectiveOperationException | LinkageError | IllegalArgumentException | ClassCastException ex) {
                owner.getLogger().fine(() -> "Custom content reload event unavailable for " + provider.getName() + ": " + ex);
            }
        }
    }

    private void invalidate(String provider) {
        if (closed || !owner.isEnabled()) {
            return;
        }
        CustomItemRegistry.invalidateCache();
        CustomBlockRegistry.invalidateCache();
        for (var subscription : subscribers) {
            Plugin plugin = subscription.owner();
            if (plugin.isEnabled()) {
                plugin.getServer().getGlobalRegionScheduler().run(plugin, task -> {
                    if (!closed && subscribers.contains(subscription) && plugin.isEnabled()) {
                        subscription.callback().accept(provider);
                    }
                });
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        subscribers.clear();
        HandlerList.unregisterAll(this);
        java.util.List<Listener> registered;
        synchronized (listeners) {
            registered = java.util.List.copyOf(listeners.values());
            listeners.clear();
        }
        registered.forEach(HandlerList::unregisterAll);
    }
}
