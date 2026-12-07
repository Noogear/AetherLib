package com.aether.protection;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongSupplier;

/**
 * Relocation-safe aggregator discovering local and Bukkit {@link ServicesManager}
 * {@link RegionQuotaProvider} registrations across sibling shadow-relocated Aether plugins.
 */
public final class RegionQuotaService {

    private static final long SERVICES_REFRESH_MS = 5_000L;

    private final LongSupplier clockMillis;
    private final CopyOnWriteArrayList<RegionQuotaProvider> localProviders = new CopyOnWriteArrayList<>();
    private volatile List<RegionQuotaProvider> snapshot = List.of();
    private volatile long snapshotExpiresAt = 0L;

    public RegionQuotaService() {
        this(System::currentTimeMillis);
    }

    RegionQuotaService(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    public void addProvider(RegionQuotaProvider provider) {
        if (provider != null && !localProviders.contains(provider)) {
            localProviders.add(provider);
            snapshotExpiresAt = 0L;
        }
    }

    public void removeProvider(RegionQuotaProvider provider) {
        if (provider != null && localProviders.remove(provider)) {
            snapshotExpiresAt = 0L;
        }
    }

    public void invalidateProviders() {
        snapshotExpiresAt = 0L;
    }

    public @Nullable RegionIdentity resolveRegion(@Nullable Location location) {
        if (location == null || location.getWorld() == null) {
            return null;
        }
        List<RegionQuotaProvider> providers = activeProviders();
        for (int i = 0, len = providers.size(); i < len; i++) {
            try {
                RegionIdentity id = providers.get(i).resolveRegion(location);
                if (id != null) {
                    return id;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * Resolves a dynamic per-region quota limit (e.g. {@code "minion_slots"}, {@code "sell_chest_slots"})
     * pushed by the region owner plugin (such as AetherSky's Limits / Public Upgrade Tree).
     */
    public OptionalInt resolveQuota(@Nullable RegionIdentity region, @Nullable String quotaKey) {
        if (region == null || quotaKey == null || quotaKey.isBlank()) {
            return OptionalInt.empty();
        }
        List<RegionQuotaProvider> providers = activeProviders();
        for (int i = 0, len = providers.size(); i < len; i++) {
            try {
                OptionalInt quota = providers.get(i).resolveQuota(region, quotaKey);
                if (quota != null && quota.isPresent()) {
                    return quota;
                }
            } catch (Throwable ignored) {
            }
        }
        return OptionalInt.empty();
    }

    public List<RegionQuotaProvider> activeProviders() {
        long now = clockMillis.getAsLong();
        if (now < snapshotExpiresAt) {
            return snapshot;
        }
        List<RegionQuotaProvider> combined = new ArrayList<>(localProviders);
        Set<Object> seenRaw = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        seenRaw.addAll(localProviders);
        try {
            Server server = Bukkit.getServer();
            if (server != null) {
                ServicesManager sm = server.getServicesManager();
                if (sm != null) {
                    collectFromServicesManager(sm, combined, seenRaw);
                }
            }
        } catch (Throwable ignored) {
        }
        List<RegionQuotaProvider> frozen = combined.isEmpty() ? List.of() : List.copyOf(combined);
        this.snapshot = frozen;
        this.snapshotExpiresAt = now + SERVICES_REFRESH_MS;
        return frozen;
    }

    static void collectFromServicesManager(
            ServicesManager sm,
            List<RegionQuotaProvider> target,
            Set<Object> seenRaw
    ) {
        Collection<RegisteredServiceProvider<RegionQuotaProvider>> direct = sm.getRegistrations(RegionQuotaProvider.class);
        for (RegisteredServiceProvider<RegionQuotaProvider> reg : direct) {
            RegionQuotaProvider p = reg.getProvider();
            if (p != null && seenRaw.add(p)) {
                target.add(p);
            }
        }
    }
}
