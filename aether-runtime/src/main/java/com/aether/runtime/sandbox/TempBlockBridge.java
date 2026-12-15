package com.aether.runtime.sandbox;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Optional shared capability bridge for temporary block placement and automatic restoration.
 */
public interface TempBlockBridge {
    boolean place(@Nullable Player actor, Location location, Material material, long durationTicks, boolean applyPhysics);
}
