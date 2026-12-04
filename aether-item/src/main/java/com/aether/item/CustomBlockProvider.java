package com.aether.item;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;

/**
 * Service Provider Interface for external custom block plugins (CraftEngine first-class,
 * plus lightweight ItemsAdder, Nexo, and Oraxen adapters) supporting fast block matching,
 * placement/material replacement, removal, and custom drop resolution.
 */
public interface CustomBlockProvider {

    String namespace();

    default Collection<String> aliases() {
        return List.of();
    }

    boolean isAvailable();

    /**
     * Extracts the provider-local custom block ID from a placed {@link Block},
     * or {@code null} if the block does not belong to this provider.
     */
    @Nullable String identifyBlock(Block block);

    /**
     * Places or replaces the block at {@code location} with the given provider-local {@code blockId}.
     */
    boolean placeBlock(Location location, String blockId);

    /**
     * Removes a placed custom block cleanly to air.
     */
    boolean removeBlock(Block block);

    /**
     * Resolves drops for breaking this custom block with an optional {@code tool}.
     * Defaults to building a single custom item matching {@code namespace + ":" + blockId}.
     */
    default List<ItemStack> resolveDrops(Block block, String blockId, @Nullable ItemStack tool) {
        ItemStack built = CustomItemRegistry.build(namespace() + ":" + blockId);
        return built != null && !built.getType().isAir() ? List.of(built) : List.of();
    }
}
