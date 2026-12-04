package com.aether.protection;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * Pure tri-state SPI for external region, island, or custom-container protection sources.
 * <p>
 * Implementations return {@link ProviderDecision#DENY} to block immediately,
 * {@link ProviderDecision#ALLOW} to authorize authoritatively (short-circuiting synthetic probes),
 * or {@link ProviderDecision#ABSTAIN} to defer to remaining providers and probes.
 * <p>
 * Register implementations via Bukkit's {@code ServicesManager}; {@link ProtectionService}
 * discovers them automatically even across shadow-relocated Aether plugins.
 */
public interface ProtectionProvider {

    default String name() {
        return getClass().getSimpleName();
    }

    /**
     * Authorizes an action initiated by an online {@link Player}.
     */
    ProviderDecision check(ProtectionAction action, Player player, Location location);

    /**
     * Authorizes an automated action attributed to an offline player UUID (e.g. offline minions).
     * Defaults to {@link ProviderDecision#ABSTAIN}.
     */
    default ProviderDecision checkOffline(ProtectionAction action, UUID playerId, Location location) {
        return ProviderDecision.ABSTAIN;
    }
}
