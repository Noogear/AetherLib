package com.aether.protection;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.plugin.ServicesManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongSupplier;

final class ServiceProviderCache<T> {
    private final Class<T> serviceType;
    private final LongSupplier clockMillis;
    private final long refreshMs;
    private final CopyOnWriteArrayList<T> local = new CopyOnWriteArrayList<>();
    private volatile List<T> snapshot = List.of();
    private volatile long expiresAt = 0L;

    ServiceProviderCache(Class<T> serviceType, LongSupplier clockMillis, long refreshMs) {
        this.serviceType = serviceType;
        this.clockMillis = clockMillis;
        this.refreshMs = refreshMs;
    }

    boolean add(T provider) {
        if (provider != null && !local.contains(provider)) {
            local.add(provider);
            expiresAt = 0L;
            return true;
        }
        return false;
    }

    boolean remove(T provider) {
        if (provider != null && local.remove(provider)) {
            expiresAt = 0L;
            return true;
        }
        return false;
    }

    boolean hasLocalProviders() { return !local.isEmpty(); }
    void invalidate() { expiresAt = 0L; }

    List<T> active() {
        long now = clockMillis.getAsLong();
        if (now < expiresAt) return snapshot;
        List<T> combined = new ArrayList<>(local);
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.addAll(local);
        try {
            Server server = Bukkit.getServer();
            ServicesManager sm = server != null ? server.getServicesManager() : null;
            if (sm != null) {
                for (var reg : sm.getRegistrations(serviceType)) {
                    T provider = reg.getProvider();
                    if (provider != null && seen.add(provider)) combined.add(provider);
                }
            }
        } catch (Throwable ignored) {}
        List<T> frozen = combined.isEmpty() ? List.of() : List.copyOf(combined);
        snapshot = frozen;
        expiresAt = now + refreshMs;
        return frozen;
    }
}
