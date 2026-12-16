package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * Shared prefix-indexed provider registry with 5-second active-provider snapshotting and
 * monotonic revision epochs backing both {@link CustomItemRegistry} and {@link CustomBlockRegistry}.
 */
final class NamespacedProviderRegistry<P> {

    private record ActiveProviders<P>(long epoch, long expiresAt, P[] providers) {}

    private final Function<P, String> namespaceFn;
    private final Function<P, Collection<String>> aliasesFn;
    private final Predicate<P> availableFn;
    private final IntFunction<P[]> arrayFactory;

    private final ConcurrentHashMap<String, P> byPrefix = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<P> providers = new CopyOnWriteArrayList<>();
    private final AtomicLong epoch = new AtomicLong();
    private volatile @Nullable ActiveProviders<P> active;

    NamespacedProviderRegistry(
            Function<P, String> namespaceFn,
            Function<P, Collection<String>> aliasesFn,
            Predicate<P> availableFn,
            IntFunction<P[]> arrayFactory
    ) {
        this.namespaceFn = namespaceFn;
        this.aliasesFn = aliasesFn;
        this.availableFn = availableFn;
        this.arrayFactory = arrayFactory;
    }

    static boolean isPluginEnabled(String name) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
        return plugin != null && plugin.isEnabled();
    }

    long epoch() {
        return epoch.get();
    }

    void bumpEpoch() {
        epoch.incrementAndGet();
    }

    @Nullable String normalizeId(@Nullable String rawId) {
        if (rawId == null) {
            return null;
        }
        String id = rawId.trim().toLowerCase(Locale.ROOT);
        int separator = id.indexOf(':');
        if (separator <= 0 || separator == id.length() - 1) {
            return id;
        }
        P provider = byPrefix.get(id.substring(0, separator).trim());
        return provider == null ? id
                : namespaceFn.apply(provider).toLowerCase(Locale.ROOT) + ":" + id.substring(separator + 1).trim();
    }

    synchronized void register(P provider) {
        Objects.requireNonNull(provider, "provider");
        if (!providers.contains(provider)) {
            providers.add(provider);
        }
        byPrefix.put(namespaceFn.apply(provider).trim().toLowerCase(Locale.ROOT), provider);
        for (String alias : aliasesFn.apply(provider)) {
            if (alias != null && !alias.isBlank()) {
                byPrefix.put(alias.trim().toLowerCase(Locale.ROOT), provider);
            }
        }
        epoch.incrementAndGet();
    }

    synchronized void unregister(@Nullable String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return;
        }
        P removed = byPrefix.remove(namespace.trim().toLowerCase(Locale.ROOT));
        if (removed != null) {
            providers.remove(removed);
            byPrefix.entrySet().removeIf(e -> e.getValue() == removed);
            epoch.incrementAndGet();
        }
    }

    Collection<P> providers() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(providers));
    }

    @Nullable P byPrefix(String lowerPrefix) {
        return byPrefix.get(lowerPrefix);
    }

    boolean hasPrefix(@Nullable String spec) {
        if (spec == null || spec.isBlank()) {
            return false;
        }
        int idx = spec.indexOf(':');
        if (idx <= 0) {
            return false;
        }
        String prefix = spec.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        return byPrefix.containsKey(prefix);
    }

    P[] activeProviders() {
        long now = System.currentTimeMillis();
        ActiveProviders<P> snapshot = active;
        if (snapshot != null && snapshot.epoch() == epoch.get() && snapshot.expiresAt() > now) {
            return snapshot.providers();
        }
        synchronized (this) {
            snapshot = active;
            long revision = epoch.get();
            if (snapshot == null || snapshot.epoch() != revision || snapshot.expiresAt() <= now) {
                P[] resolved = providers.stream().filter(availableFn).toArray(arrayFactory);
                snapshot = new ActiveProviders<>(revision, now + 5000L, resolved);
                active = snapshot;
            }
            return snapshot.providers();
        }
    }
}
