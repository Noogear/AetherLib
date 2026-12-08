package com.aether.protection;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-compile-dependency {@link MethodHandle}-cached protection bridge for third-party custom block
 * and furniture plugins (CraftEngine, ItemsAdder, Nexo, Oraxen).
 * <p>
 * Supports deferred plugin enable registration so {@code load: STARTUP} hosts automatically hook
 * custom-block plugins that enable in {@code POSTWORLD}, and caches event accessors per event class
 * via {@link ClassValue} for zero hot-path reflection overhead.
 */
public final class CustomBlockProtectionBridge {

    public enum TargetKind {
        BLOCK,
        FURNITURE
    }

    public record EventSpec(
            String pluginName,
            String className,
            ProtectionAction action,
            TargetKind kind
    ) {
    }

    @FunctionalInterface
    public interface Policy {
        boolean isAllowed(Player player, Location location, ProtectionAction action, TargetKind kind);
    }

    public static final List<EventSpec> DEFAULT_EVENTS = List.of(
            // CraftEngine (first-class)
            new EventSpec("CraftEngine", "net.momirealms.craftengine.bukkit.api.event.CustomBlockBreakEvent", ProtectionAction.BREAK, TargetKind.BLOCK),
            new EventSpec("CraftEngine", "net.momirealms.craftengine.bukkit.api.event.CustomBlockPlaceEvent", ProtectionAction.PLACE, TargetKind.BLOCK),
            new EventSpec("CraftEngine", "net.momirealms.craftengine.bukkit.api.event.CustomBlockInteractEvent", ProtectionAction.INTERACT, TargetKind.BLOCK),
            new EventSpec("CraftEngine", "net.momirealms.craftengine.bukkit.api.event.FurnitureBreakEvent", ProtectionAction.BREAK, TargetKind.FURNITURE),
            new EventSpec("CraftEngine", "net.momirealms.craftengine.bukkit.api.event.FurniturePlaceEvent", ProtectionAction.PLACE, TargetKind.FURNITURE),
            new EventSpec("CraftEngine", "net.momirealms.craftengine.bukkit.api.event.FurnitureInteractEvent", ProtectionAction.INTERACT, TargetKind.FURNITURE),
            // ItemsAdder
            new EventSpec("ItemsAdder", "dev.lone.itemsadder.api.Events.CustomBlockBreakEvent", ProtectionAction.BREAK, TargetKind.BLOCK),
            new EventSpec("ItemsAdder", "dev.lone.itemsadder.api.Events.CustomBlockPlaceEvent", ProtectionAction.PLACE, TargetKind.BLOCK),
            new EventSpec("ItemsAdder", "dev.lone.itemsadder.api.Events.CustomBlockInteractEvent", ProtectionAction.INTERACT, TargetKind.BLOCK),
            new EventSpec("ItemsAdder", "dev.lone.itemsadder.api.Events.FurnitureBreakEvent", ProtectionAction.BREAK, TargetKind.FURNITURE),
            new EventSpec("ItemsAdder", "dev.lone.itemsadder.api.Events.FurniturePlaceSuccessEvent", ProtectionAction.PLACE, TargetKind.FURNITURE),
            new EventSpec("ItemsAdder", "dev.lone.itemsadder.api.Events.FurnitureInteractEvent", ProtectionAction.INTERACT, TargetKind.FURNITURE),
            // Nexo
            new EventSpec("Nexo", "com.nexomc.nexo.api.events.custom_block.NexoBlockBreakEvent", ProtectionAction.BREAK, TargetKind.BLOCK),
            new EventSpec("Nexo", "com.nexomc.nexo.api.events.custom_block.NexoBlockPlaceEvent", ProtectionAction.PLACE, TargetKind.BLOCK),
            new EventSpec("Nexo", "com.nexomc.nexo.api.events.furniture.NexoFurnitureBreakEvent", ProtectionAction.BREAK, TargetKind.FURNITURE),
            new EventSpec("Nexo", "com.nexomc.nexo.api.events.furniture.NexoFurniturePlaceEvent", ProtectionAction.PLACE, TargetKind.FURNITURE),
            // Oraxen
            new EventSpec("Oraxen", "io.th0rgal.oraxen.api.events.noteblock.OraxenNoteBlockBreakEvent", ProtectionAction.BREAK, TargetKind.BLOCK),
            new EventSpec("Oraxen", "io.th0rgal.oraxen.api.events.noteblock.OraxenNoteBlockPlaceEvent", ProtectionAction.PLACE, TargetKind.BLOCK),
            new EventSpec("Oraxen", "io.th0rgal.oraxen.api.events.furniture.OraxenFurnitureBreakEvent", ProtectionAction.BREAK, TargetKind.FURNITURE),
            new EventSpec("Oraxen", "io.th0rgal.oraxen.api.events.furniture.OraxenFurniturePlaceEvent", ProtectionAction.PLACE, TargetKind.FURNITURE)
    );

    private enum LocationKind {
        LOCATION,
        BLOCK,
        ENTITY,
        NONE
    }

    private record EventAccessors(
            @Nullable MethodHandle playerHandle,
            @Nullable MethodHandle locationHandle,
            LocationKind locationKind
    ) {
    }

    private static final ClassValue<EventAccessors> ACCESSOR_CACHE = new ClassValue<>() {
        @Override
        protected EventAccessors computeValue(Class<?> type) {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodHandle playerHandle = findZeroArgHandle(lookup, type, new String[]{"getPlayer", "player"});
            MethodHandle locHandle = findZeroArgHandle(lookup, type, new String[]{"getLocation", "location"});
            if (locHandle != null) {
                return new EventAccessors(playerHandle, locHandle, LocationKind.LOCATION);
            }
            MethodHandle blockHandle = findZeroArgHandle(lookup, type, new String[]{"getBlock", "bukkitBlock", "block"});
            if (blockHandle != null) {
                return new EventAccessors(playerHandle, blockHandle, LocationKind.BLOCK);
            }
            MethodHandle entityHandle = findZeroArgHandle(lookup, type, new String[]{"getBukkitEntity", "getBaseEntity", "entity"});
            if (entityHandle != null) {
                return new EventAccessors(playerHandle, entityHandle, LocationKind.ENTITY);
            }
            return new EventAccessors(playerHandle, null, LocationKind.NONE);
        }
    };

    private CustomBlockProtectionBridge() {
    }

    public static AutoCloseable install(Plugin plugin, Policy policy) {
        return install(plugin, EventPriority.HIGH, DEFAULT_EVENTS, policy);
    }

    public static AutoCloseable install(
            Plugin plugin,
            EventPriority priority,
            List<EventSpec> eventSpecs,
            Policy policy
    ) {
        Objects.requireNonNull(plugin, "plugin");
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(eventSpecs, "eventSpecs");
        Objects.requireNonNull(policy, "policy");

        Set<String> registeredClasses = ConcurrentHashMap.newKeySet();
        Listener listener = new Listener() {
            @EventHandler(priority = EventPriority.MONITOR)
            public void onPluginEnable(PluginEnableEvent event) {
                String enabledName = event.getPlugin().getName();
                for (EventSpec spec : eventSpecs) {
                    if (spec.pluginName().equalsIgnoreCase(enabledName) && !registeredClasses.contains(spec.className())) {
                        registerEvent(plugin, this, priority, spec, policy, registeredClasses);
                    }
                }
            }
        };

        if (Bukkit.getServer() != null) {
            for (EventSpec spec : eventSpecs) {
                registerEvent(plugin, listener, priority, spec, policy, registeredClasses);
            }
            Bukkit.getPluginManager().registerEvents(listener, plugin);
        }
        return () -> HandlerList.unregisterAll(listener);
    }

    @SuppressWarnings("unchecked")
    private static void registerEvent(
            Plugin plugin,
            Listener listener,
            EventPriority priority,
            EventSpec spec,
            Policy policy,
            Set<String> registeredClasses
    ) {
        if (!registeredClasses.add(spec.className())) {
            return;
        }
        try {
            Class<?> raw = Class.forName(spec.className());
            if (!Event.class.isAssignableFrom(raw) || !Cancellable.class.isAssignableFrom(raw)) {
                registeredClasses.remove(spec.className());
                return;
            }
            Class<? extends Event> eventClass = (Class<? extends Event>) raw;
            Bukkit.getPluginManager().registerEvent(eventClass, listener, priority, (l, ev) -> {
                if (!(ev instanceof Cancellable cancellable) || cancellable.isCancelled()) {
                    return;
                }
                Player player = extractPlayer(ev);
                Location loc = extractLocation(ev);
                if (player == null || loc == null || loc.getWorld() == null) {
                    return;
                }
                if (!policy.isAllowed(player, loc, spec.action(), spec.kind())) {
                    cancellable.setCancelled(true);
                }
            }, plugin, true);
        } catch (ClassNotFoundException ignored) {
            registeredClasses.remove(spec.className());
        } catch (Throwable ignored) {
            registeredClasses.remove(spec.className());
        }
    }

    private static final ClassValue<@Nullable MethodHandle> PLATFORM_PLAYER_CACHE = new ClassValue<>() {
        @Override
        protected @Nullable MethodHandle computeValue(Class<?> type) {
            try {
                Method m = type.getMethod("platformPlayer");
                return MethodHandles.publicLookup().unreflect(m)
                        .asType(java.lang.invoke.MethodType.methodType(Object.class, Object.class));
            } catch (Throwable ignored) {
                return null;
            }
        }
    };

    public static @Nullable Player extractPlayer(@Nullable Object event) {
        if (event == null) {
            return null;
        }
        EventAccessors acc = ACCESSOR_CACHE.get(event.getClass());
        if (acc.playerHandle() == null) {
            return null;
        }
        try {
            Object res = acc.playerHandle().invoke(event);
            if (res instanceof Player p) {
                return p;
            }
            // Support CraftEngine Player wrapper exposing platformPlayer() via cached exact MethodHandle
            if (res != null) {
                MethodHandle handle = PLATFORM_PLAYER_CACHE.get(res.getClass());
                if (handle != null && handle.invokeExact(res) instanceof Player bp) {
                    return bp;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static @Nullable Location extractLocation(@Nullable Object event) {
        if (event == null) {
            return null;
        }
        EventAccessors acc = ACCESSOR_CACHE.get(event.getClass());
        if (acc.locationHandle() == null) {
            return null;
        }
        try {
            Object res = acc.locationHandle().invoke(event);
            return switch (acc.locationKind()) {
                case LOCATION -> res instanceof Location l ? l : null;
                case BLOCK -> res instanceof Block b ? b.getLocation() : null;
                case ENTITY -> res instanceof Entity e ? e.getLocation() : null;
                case NONE -> null;
            };
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable MethodHandle findZeroArgHandle(MethodHandles.Lookup lookup, Class<?> type, String[] candidates) {
        for (String name : candidates) {
            try {
                Method m = type.getMethod(name);
                return lookup.unreflect(m);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}
