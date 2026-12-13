package com.aether.hook.content;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Shared {@link MethodHandle}-based provider metadata and reflective binding utilities for
 * external custom-content ecosystems (CraftEngine, ItemsAdder, Nexo, Oraxen).
 */
public final class CustomContentProviders {

    private static final Map<String, String> RELOAD_EVENTS = Map.of(
            "CraftEngine", "net.momirealms.craftengine.bukkit.api.event.CraftEngineReloadEvent",
            "ItemsAdder", "dev.lone.itemsadder.api.Events.ItemsAdderLoadDataEvent",
            "Nexo", "com.nexomc.nexo.api.events.NexoItemsLoadedEvent",
            "Oraxen", "io.th0rgal.oraxen.api.events.OraxenItemsLoadedEvent"
    );

    private CustomContentProviders() {
    }

    public static Map<String, String> reloadEventClasses() {
        return RELOAD_EVENTS;
    }

    public static boolean isKnownProvider(@Nullable String pluginName) {
        return pluginName != null && RELOAD_EVENTS.containsKey(pluginName);
    }

    public static boolean isProviderEnabled(String pluginName) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin(pluginName);
        return plugin != null && plugin.isEnabled();
    }

    public static MethodHandle findStatic(Class<?> owner, String name, MethodType type)
            throws NoSuchMethodException, IllegalAccessException {
        return MethodHandles.publicLookup().findStatic(owner, name, type);
    }

    public static MethodHandle findVirtual(Class<?> owner, String name, MethodType type)
            throws NoSuchMethodException, IllegalAccessException {
        return MethodHandles.publicLookup().findVirtual(owner, name, type);
    }

    public static MethodHandle unreflect(Method method) throws IllegalAccessException {
        return MethodHandles.publicLookup().unreflect(method);
    }
}
