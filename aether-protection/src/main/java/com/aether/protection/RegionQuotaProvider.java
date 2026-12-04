package com.aether.protection;

import org.bukkit.Location;
import org.jetbrains.annotations.Nullable;

/**
 * SPI for island or claim plugins to expose stable region identities for per-region entity/block quotas.
 * <p>
 * Register implementations via Bukkit's {@code ServicesManager}; {@link RegionQuotaService}
 * discovers them automatically even across shadow-relocated Aether plugins.
 */
@FunctionalInterface
public interface RegionQuotaProvider {

    /**
     * Resolves the owning region at {@code location}, or {@code null} if {@code location}
     * is outside any managed region.
     */
    @Nullable RegionIdentity resolveRegion(@Nullable Location location);
}
