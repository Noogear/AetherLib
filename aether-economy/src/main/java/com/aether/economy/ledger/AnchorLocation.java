package com.aether.economy.ledger;

import java.util.Objects;

/** Block coordinate anchor for island/region routing without holding strong Bukkit Location references. */
public record AnchorLocation(String world, int x, int y, int z) {
    public AnchorLocation {
        Objects.requireNonNull(world, "world");
        if (world.isBlank()) throw new IllegalArgumentException("Empty world");
    }
}
