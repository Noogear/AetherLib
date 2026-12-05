package com.aether.protection;

import org.bukkit.Location;
import org.jetbrains.annotations.Nullable;

import java.util.OptionalInt;

/**
 * SPI for island or claim plugins to expose stable region identities and optional dynamic
 * per-region quota overrides (e.g. island upgrade tree minion/chest slot limits).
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

    /**
     * Resolves an optional dynamic quota limit override for {@code quotaKey} (e.g.
     * {@code "minion_slots"}, {@code "sell_chest_slots"}) within {@code region}.
     * Returns {@link OptionalInt#empty()} if this provider does not override that quota.
     */
    default OptionalInt resolveQuota(@Nullable RegionIdentity region, String quotaKey) {
        return OptionalInt.empty();
    }
}
