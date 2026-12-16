package com.aether.protection;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.OptionalInt;
import java.util.function.LongSupplier;

/**
 * Aggregator discovering local and Bukkit {@code ServicesManager} {@link RegionQuotaProvider} registrations,
 * with shared {@link AetherServiceHub} singleton hosting and automatic service-registration cache invalidation.
 */
public final class RegionQuotaService implements Listener, AutoCloseable {

    public enum CapMergeMode {
        /** Takes {@code Math.max(baseCap, regionQuota)} (e.g. Chests, Minions). */
        MAX,
        /** Overrides {@code baseCap} with {@code regionQuota} when present (e.g. PlayerShop). */
        OVERRIDE
    }

    private static final long SERVICES_REFRESH_MS = 5_000L;
    private final ServiceProviderCache<RegionQuotaProvider> cache;
    private final boolean registeredListener;

    public static RegionQuotaService shared(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(RegionQuotaService.class, RegionQuotaService::new);
    }

    public RegionQuotaService() {
        this(System::currentTimeMillis, null);
    }

    private RegionQuotaService(Plugin host) {
        this(System::currentTimeMillis, host);
    }

    RegionQuotaService(LongSupplier clockMillis) {
        this(clockMillis, null);
    }

    private RegionQuotaService(LongSupplier clockMillis, @Nullable Plugin host) {
        this.cache = new ServiceProviderCache<>(RegionQuotaProvider.class, clockMillis, SERVICES_REFRESH_MS);
        if (host != null && Bukkit.getServer() != null) {
            host.getServer().getPluginManager().registerEvents(this, host);
            this.registeredListener = true;
        } else {
            this.registeredListener = false;
        }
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

    /**
     * Resolves an effective cap for {@code region} merging any region-provided quota with {@code baseCap}.
     */
    public int resolveEffectiveCap(
            @Nullable RegionIdentity region,
            @Nullable String quotaKey,
            int baseCap,
            CapMergeMode mergeMode
    ) {
        OptionalInt dynamic = resolveQuota(region, quotaKey);
        if (dynamic.isEmpty()) {
            return baseCap;
        }
        int resolved = dynamic.getAsInt();
        return mergeMode == CapMergeMode.OVERRIDE ? resolved : Math.max(baseCap, resolved);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceRegister(ServiceRegisterEvent event) {
        if (event.getProvider().getService() == RegionQuotaProvider.class) {
            cache.invalidate();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceUnregister(ServiceUnregisterEvent event) {
        if (event.getProvider().getService() == RegionQuotaProvider.class) {
            cache.invalidate();
        }
    }

    @Override
    public void close() {
        if (registeredListener) {
            HandlerList.unregisterAll(this);
        }
        cache.invalidate();
    }
}
