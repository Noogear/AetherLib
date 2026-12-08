package com.aether.protection;

import org.bukkit.Location;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.OptionalInt;
import java.util.function.LongSupplier;

/**
 * Aggregator discovering local and Bukkit {@code ServicesManager} {@link RegionQuotaProvider} registrations.
 */
public final class RegionQuotaService {

    private static final long SERVICES_REFRESH_MS = 5_000L;
    private final ServiceProviderCache<RegionQuotaProvider> cache;

    public RegionQuotaService() {
        this(System::currentTimeMillis);
    }

    RegionQuotaService(LongSupplier clockMillis) {
        this.cache = new ServiceProviderCache<>(RegionQuotaProvider.class, clockMillis, SERVICES_REFRESH_MS);
    }

    public void addProvider(RegionQuotaProvider provider) { cache.add(provider); }
    public void removeProvider(RegionQuotaProvider provider) { cache.remove(provider); }
    public void invalidateProviders() { cache.invalidate(); }
    public List<RegionQuotaProvider> activeProviders() { return cache.active(); }

    public @Nullable RegionIdentity resolveRegion(@Nullable Location location) {
        if (location == null || location.getWorld() == null) return null;
        List<RegionQuotaProvider> providers = cache.active();
        for (int i = 0, len = providers.size(); i < len; i++) {
            try {
                RegionIdentity id = providers.get(i).resolveRegion(location);
                if (id != null) return id;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public OptionalInt resolveQuota(@Nullable RegionIdentity region, @Nullable String quotaKey) {
        if (region == null || quotaKey == null || quotaKey.isBlank()) return OptionalInt.empty();
        List<RegionQuotaProvider> providers = cache.active();
        for (int i = 0, len = providers.size(); i < len; i++) {
            try {
                OptionalInt quota = providers.get(i).resolveQuota(region, quotaKey);
                if (quota != null && quota.isPresent()) return quota;
            } catch (Throwable ignored) {}
        }
        return OptionalInt.empty();
    }
}
