package com.aether.runtime.hub;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;

/**
 * Lock-free, event-invalidated service discovery facade over Bukkit's {@code ServicesManager}.
 * Caches lookups by service class identity via {@link ClassValue}, including absence, so
 * unloaded plugins never retain class references and hot paths incur zero lock contention.
 */
public final class AetherServices implements Listener {
    private static final Object MISSING = new Object();

    private static final class Slot {
        volatile Object value;
    }

    /**
     * Lightweight, reusable zero-lock handle bound to a single service type.
     */
    public static final class ServiceRef<T> {
        private final Class<T> type;
        private final Slot slot;

        private ServiceRef(Class<T> type) {
            this.type = type;
            this.slot = CACHE.get(type);
        }

        public @Nullable T get() {
            if (Bukkit.getServer() == null) return null;
            Slot current = CACHE.get(type);
            Object value = current.value;
            if (value == null) {
                T loaded = Bukkit.getServicesManager().load(type);
                value = loaded == null ? MISSING : loaded;
                current.value = value;
            }
            return value == MISSING ? null : type.cast(value);
        }

        public Optional<T> find() {
            return Optional.ofNullable(get());
        }

        public T require() {
            T found = get();
            if (found == null) {
                throw new IllegalStateException("Required service is not registered: " + type.getName());
            }
            return found;
        }
    }

    private static final ClassValue<Slot> CACHE = new ClassValue<>() {
        @Override protected Slot computeValue(Class<?> type) { return new Slot(); }
    };

    public static <T> @Nullable T find(Class<T> type) {
        Objects.requireNonNull(type, "type");
        if (Bukkit.getServer() == null) return null;
        Slot slot = CACHE.get(type);
        Object value = slot.value;
        if (value == null) {
            T loaded = Bukkit.getServicesManager().load(type);
            value = loaded == null ? MISSING : loaded;
            slot.value = value;
        }
        return value == MISSING ? null : type.cast(value);
    }

    /**
     * Resolves a service using the lock-free cache on live servers, or falls back to the supplied
     * plugin's mock {@code Server} during headless unit tests where {@code Bukkit.getServer()} is null.
     */
    public static <T> @Nullable T find(@Nullable Plugin owner, Class<T> type) {
        Objects.requireNonNull(type, "type");
        if (Bukkit.getServer() != null) {
            return find(type);
        }
        if (owner == null || owner.getServer() == null || owner.getServer().getServicesManager() == null) {
            return null;
        }
        return owner.getServer().getServicesManager().load(type);
    }

    public static <T> Optional<T> findOptional(Class<T> type) {
        return Optional.ofNullable(find(type));
    }

    public static <T> T require(Class<T> type) {
        T found = find(type);
        if (found == null) {
            throw new IllegalStateException("Required service is not registered: " + type.getName());
        }
        return found;
    }

    public static <T> ServiceRef<T> watch(Class<T> type) {
        Objects.requireNonNull(type, "type");
        return new ServiceRef<>(type);
    }

    /**
     * Registers a service provider into Bukkit's {@code ServicesManager} and returns a
     * deterministic {@link AutoCloseable} handle that unregisters it and invalidates the cache.
     */
    public static <T> AutoCloseable register(Plugin owner, Class<T> type, T implementation, ServicePriority priority) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(implementation, "implementation");
        Objects.requireNonNull(priority, "priority");
        var manager = owner.getServer().getServicesManager();
        manager.register(type, implementation, owner, priority);
        invalidate(type);
        return () -> {
            manager.unregister(type, implementation);
            invalidate(type);
        };
    }

    public static void invalidate(Class<?> type) {
        if (type != null) {
            CACHE.remove(type);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void registered(ServiceRegisterEvent event) {
        CACHE.remove(event.getProvider().getService());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void unregistered(ServiceUnregisterEvent event) {
        CACHE.remove(event.getProvider().getService());
    }
}
