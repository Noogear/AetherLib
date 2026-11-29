package com.aether.protection;

import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * SPI for external region, island, or custom-container protection sources.
 * <p>
 * Simple providers may override the boolean {@code can*} methods (returning {@code false} to deny
 * and {@code true} to abstain). Authoritative providers that own specific blocks or regions may
 * override {@link #check(ProtectionAction, Player, Location)} to return {@link ProviderDecision#ALLOW}
 * (short-circuiting synthetic event probes), {@link ProviderDecision#DENY}, or {@link ProviderDecision#ABSTAIN}.
 */
public interface ProtectionProvider {

    default String name() {
        return getClass().getSimpleName();
    }

    default boolean canPlace(Player player, Location location) {
        return true;
    }

    default boolean canBreak(Player player, Location location) {
        return true;
    }

    default boolean canOpenContainer(Player player, Location location) {
        return true;
    }

    default boolean canInteract(Player player, Location location) {
        return true;
    }

    /**
     * Tri-state evaluation entry point. Defaults to delegating to the boolean {@code can*} methods,
     * mapping {@code false} to {@link ProviderDecision#DENY} and {@code true} to {@link ProviderDecision#ABSTAIN}.
     */
    default ProviderDecision check(ProtectionAction action, Player player, Location location) {
        boolean allowed = switch (action) {
            case PLACE -> canPlace(player, location);
            case BREAK -> canBreak(player, location);
            case OPEN_CONTAINER -> canOpenContainer(player, location);
            case INTERACT -> canInteract(player, location);
        };
        return allowed ? ProviderDecision.ABSTAIN : ProviderDecision.DENY;
    }
}
