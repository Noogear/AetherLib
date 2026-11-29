package com.aether.hook;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Event-driven optional-plugin hook that fires immediately if the target plugin is already enabled,
 * or waits for {@link PluginEnableEvent} and unregisters itself upon firing (zero steady-state overhead).
 *
 * <p>Solves Paper plugin load-ordering issues when hooking legacy soft dependencies such as
 * PacketEvents, Vault, PlaceholderAPI, LuckPerms, WorldGuard, or SkinsRestorer.
 */
public final class DeferredPluginHook implements Listener {

    private static final List<DeferredPluginHook> PENDING = new CopyOnWriteArrayList<>();

    private final Plugin owner;
    private final String pluginName;
    private final Runnable hook;
    private final AtomicBoolean fired = new AtomicBoolean(false);
    private final AtomicBoolean listening = new AtomicBoolean(false);

    private DeferredPluginHook(Plugin owner, String pluginName, Runnable hook) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.pluginName = Objects.requireNonNull(pluginName, "pluginName");
        this.hook = Objects.requireNonNull(hook, "hook");
    }

    public static void whenEnabled(Plugin owner, String pluginName, Runnable hook) {
        DeferredPluginHook deferred = new DeferredPluginHook(owner, pluginName, hook);
        if (Bukkit.getServer() == null) {
            return;
        }
        if (Bukkit.getPluginManager().isPluginEnabled(pluginName)) {
            deferred.fireOnce();
            return;
        }
        if (deferred.listening.compareAndSet(false, true)) {
            PENDING.add(deferred);
            Bukkit.getPluginManager().registerEvents(deferred, owner);
        }
    }

    public static void detachAll(Plugin owner) {
        for (DeferredPluginHook hook : PENDING) {
            if (hook.owner.equals(owner)) {
                hook.unregister();
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin().getName().equalsIgnoreCase(pluginName)) {
            fireOnce();
        }
    }

    private void fireOnce() {
        if (!fired.compareAndSet(false, true)) {
            return;
        }
        unregister();
        try {
            hook.run();
        } catch (Throwable ex) {
            owner.getLogger().warning("Deferred hook for '" + pluginName + "' failed: " + ex.getMessage());
        }
    }

    private void unregister() {
        if (listening.compareAndSet(true, false)) {
            HandlerList.unregisterAll(this);
            PENDING.remove(this);
        }
    }
}
