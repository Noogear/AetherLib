package com.aether.hook;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Event-driven optional-plugin hook that fires immediately if the target plugin is already enabled,
 * or waits for {@link PluginEnableEvent}, returning an {@link AutoCloseable} handle for individual
 * addon teardown and optionally reacting to {@link PluginDisableEvent}.
 */
public final class DeferredPluginHook implements Listener, AutoCloseable {

    private static final List<DeferredPluginHook> PENDING = new CopyOnWriteArrayList<>();

    private final Plugin owner;
    private final String pluginName;
    private final Runnable onEnable;
    private final @Nullable Runnable onDisable;
    private final AtomicBoolean active = new AtomicBoolean(false);
    private final AtomicBoolean listening = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private DeferredPluginHook(Plugin owner, String pluginName, Runnable onEnable, @Nullable Runnable onDisable) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.pluginName = Objects.requireNonNull(pluginName, "pluginName");
        this.onEnable = Objects.requireNonNull(onEnable, "onEnable");
        this.onDisable = onDisable;
    }

    public static AutoCloseable whenEnabled(Plugin owner, String pluginName, Runnable hook) {
        return whenEnabled(owner, pluginName, hook, null);
    }

    public static AutoCloseable whenEnabled(
            Plugin owner,
            String pluginName,
            Runnable onEnable,
            @Nullable Runnable onDisable
    ) {
        DeferredPluginHook deferred = new DeferredPluginHook(owner, pluginName, onEnable, onDisable);
        if (Bukkit.getServer() == null) {
            return deferred;
        }
        boolean watchDisable = onDisable != null;
        if (Bukkit.getPluginManager().isPluginEnabled(pluginName)) {
            deferred.fireEnable();
            if (!watchDisable) {
                return deferred;
            }
        }
        if (deferred.listening.compareAndSet(false, true)) {
            PENDING.add(deferred);
            Bukkit.getPluginManager().registerEvents(deferred, owner);
        }
        return deferred;
    }

    public static void detachAll(Plugin owner) {
        for (DeferredPluginHook hook : PENDING) {
            if (hook.owner.equals(owner)) {
                hook.close();
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        if (!closed.get() && event.getPlugin().getName().equalsIgnoreCase(pluginName)) {
            fireEnable();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        if (!closed.get() && event.getPlugin().getName().equalsIgnoreCase(pluginName)) {
            fireDisable();
        }
    }

    private void fireEnable() {
        if (!active.compareAndSet(false, true)) {
            return;
        }
        if (onDisable == null) {
            unregister();
        }
        try {
            onEnable.run();
        } catch (Throwable ex) {
            owner.getLogger().warning("Deferred hook for '" + pluginName + "' failed: " + ex.getMessage());
        }
    }

    private void fireDisable() {
        if (!active.compareAndSet(true, false)) {
            return;
        }
        if (onDisable != null) {
            try {
                onDisable.run();
            } catch (Throwable ex) {
                owner.getLogger().warning("Deferred disable hook for '" + pluginName + "' failed: " + ex.getMessage());
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        unregister();
    }

    private void unregister() {
        if (listening.compareAndSet(true, false)) {
            HandlerList.unregisterAll(this);
            PENDING.remove(this);
        }
    }
}
