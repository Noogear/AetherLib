package com.aether.objective;

import com.aether.runtime.hub.AetherServices;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Policy SPI controlling whether a block, entity, or location is eligible for
 * {@code interactive:nearby_scan} when {@code own-island-only: true} is enabled.
 */
@FunctionalInterface
public interface NearbyScanPolicy {
    boolean allowBlock(Player player, Block block);

    default boolean allowEntity(Player player, Entity entity) {
        return allowLocation(player, entity.getLocation());
    }

    default boolean allowLocation(Player player, Location location) {
        return true;
    }

    static AutoCloseable register(Plugin owner, NearbyScanPolicy policy) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(policy, "policy");
        return AetherServices.register(owner, NearbyScanPolicy.class, policy, ServicePriority.Normal);
    }

    static @Nullable NearbyScanPolicy find() {
        return AetherServices.find(NearbyScanPolicy.class);
    }
}
