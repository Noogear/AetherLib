package com.aether.protection;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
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

    static final String RELOCATED_INTERFACE_SUFFIX = ".aether.protection.RegionQuotaProvider";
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

    @SuppressWarnings({"rawtypes", "unchecked"})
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
        for (Class<?> serviceType : sm.getKnownServices()) {
            if (serviceType == RegionQuotaProvider.class || !matchesRelocatedService(serviceType)) {
                continue;
            }
            Collection<RegisteredServiceProvider<?>> regs = (Collection) sm.getRegistrations((Class) serviceType);
            for (RegisteredServiceProvider<?> reg : regs) {
                Object raw = reg.getProvider();
                if (raw == null || !seenRaw.add(raw)) {
                    continue;
                }
                RegionQuotaProvider bridged = bridgeForeignProvider(serviceType, raw);
                if (bridged != null) {
                    target.add(bridged);
                }
            }
        }
    }

    static boolean matchesRelocatedService(Class<?> serviceType) {
        String name = serviceType.getName();
        return name.endsWith(RELOCATED_INTERFACE_SUFFIX) || "com.aether.protection.RegionQuotaProvider".equals(name);
    }

    static @Nullable RegionQuotaProvider bridgeForeignProvider(Class<?> serviceInterface, Object instance) {
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            java.lang.reflect.Method resolveMethod = serviceInterface.getMethod("resolveRegion", Location.class);
            Class<?> identityClass = resolveMethod.getReturnType();
            MethodHandle resolveHandle = lookup.unreflect(resolveMethod);
            MethodHandle providerHandle = lookup.findVirtual(identityClass, "provider", MethodType.methodType(String.class));
            MethodHandle idHandle = lookup.findVirtual(identityClass, "id", MethodType.methodType(String.class));
            MethodHandle quotaHandle = null;
            MethodHandle identityCtor = null;
            try {
                java.lang.reflect.Method quotaMethod = serviceInterface.getMethod("resolveQuota", identityClass, String.class);
                quotaHandle = lookup.unreflect(quotaMethod);
                identityCtor = lookup.findConstructor(identityClass, MethodType.methodType(void.class, String.class, String.class));
            } catch (Throwable ignored) {
            }
            MethodHandle finalQuotaHandle = quotaHandle;
            MethodHandle finalIdentityCtor = identityCtor;
            return new RegionQuotaProvider() {
                @Override
                public @Nullable RegionIdentity resolveRegion(@Nullable Location loc) {
                    try {
                        Object remoteId = resolveHandle.invoke(instance, loc);
                        if (remoteId == null) {
                            return null;
                        }
                        String prov = (String) providerHandle.invoke(remoteId);
                        String id = (String) idHandle.invoke(remoteId);
                        return (prov != null && !prov.isBlank() && id != null && !id.isBlank())
                                ? new RegionIdentity(prov, id)
                                : null;
                    } catch (Throwable ignored) {
                        return null;
                    }
                }

                @Override
                public OptionalInt resolveQuota(@Nullable RegionIdentity region, String quotaKey) {
                    if (finalQuotaHandle == null || finalIdentityCtor == null || region == null) {
                        return OptionalInt.empty();
                    }
                    try {
                        Object remoteIdentity = finalIdentityCtor.invoke(region.provider(), region.id());
                        Object res = finalQuotaHandle.invoke(instance, remoteIdentity, quotaKey);
                        return res instanceof OptionalInt opt ? opt : OptionalInt.empty();
                    } catch (Throwable ignored) {
                        return OptionalInt.empty();
                    }
                }
            };
        } catch (Throwable ignored) {
            return null;
        }
    }
}
