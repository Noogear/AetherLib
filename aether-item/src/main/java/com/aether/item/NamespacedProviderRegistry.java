package com.aether.item;

import com.aether.registry.RegistrationHandle;
import com.aether.registry.TypeRegistry;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * Shared {@link TypeRegistry}-backed prefix-indexed provider registry with 5-second active-provider
 * snapshotting and monotonic revision epochs backing both {@link CustomItemRegistry} and {@link CustomBlockRegistry}.
 */
final class NamespacedProviderRegistry<P> {

    private record ActiveProviders<P>(long epoch, long expiresAt, P[] providers) {}

    private static final Comparator<TypeRegistry.Entry<?>> REGISTRATION_ORDER = Comparator
            .<TypeRegistry.Entry<?>>comparingInt(TypeRegistry.Entry::priority).reversed()
            .thenComparingLong(TypeRegistry.Entry::sequence);

    private final Function<P, String> namespaceFn;
    private final Function<P, Collection<String>> aliasesFn;
    private final Predicate<P> availableFn;
    private final IntFunction<P[]> arrayFactory;

    private final TypeRegistry<P> registry = new TypeRegistry<>();
    private final Map<String, RegistrationHandle> activeHandles = new HashMap<>();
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
        P provider = registry.find(id.substring(0, separator)).orElse(null);
        return provider == null ? id
                : namespaceFn.apply(provider).toLowerCase(Locale.ROOT) + ":" + id.substring(separator + 1).trim();
    }

    synchronized void register(P provider) {
        Objects.requireNonNull(provider, "provider");
        String primary = TypeRegistry.normalizeKey(namespaceFn.apply(provider));
        RegistrationHandle previous = activeHandles.remove(primary);
        if (previous != null) {
            previous.close();
        }
        Collection<String> aliases = aliasesFn.apply(provider);
        RegistrationHandle handle = registry.register(
                primary, provider, primary, TypeRegistry.DEFAULT_PRIORITY, aliases == null ? List.of() : aliases);
        activeHandles.put(primary, handle);
        epoch.incrementAndGet();
    }

    synchronized void unregister(@Nullable String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return;
        }
        var found = registry.findEntry(namespace);
        if (found.isEmpty()) {
            return;
        }
        RegistrationHandle handle = activeHandles.remove(found.get().primaryKey());
        if (handle != null) {
            handle.close();
            epoch.incrementAndGet();
        }
    }

    Collection<P> providers() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(orderedProviders()));
    }

    @Nullable P byPrefix(String lowerPrefix) {
        return registry.find(lowerPrefix).orElse(null);
    }

    boolean hasPrefix(@Nullable String spec) {
        if (spec == null || spec.isBlank()) {
            return false;
        }
        int idx = spec.indexOf(':');
        if (idx <= 0) {
            return false;
        }
        return registry.contains(spec.substring(0, idx));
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
                P[] resolved = orderedProviders().stream().filter(availableFn).toArray(arrayFactory);
                snapshot = new ActiveProviders<>(revision, now + 5000L, resolved);
                active = snapshot;
            }
            return snapshot.providers();
        }
    }

    private List<P> orderedProviders() {
        return registry.entries().stream()
                .sorted(REGISTRATION_ORDER)
                .map(TypeRegistry.Entry::value)
                .toList();
    }
}
