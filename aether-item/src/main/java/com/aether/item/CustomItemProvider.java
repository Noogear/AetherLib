package com.aether.item;

import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;

/**
 * Service Provider Interface for external custom item plugins (CraftEngine, etc.).
 */
public interface CustomItemProvider {

    /**
     * Primary namespace prefix (e.g. {@code "craftengine"}).
     */
    String namespace();

    /**
     * Optional short aliases (e.g. {@code "ce"}).
     */
    default Collection<String> aliases() {
        return List.of();
    }

    /**
     * Whether the backing plugin is currently enabled and ready.
     */
    boolean isAvailable();

    /**
     * Builds a fresh {@link ItemStack} for the given provider-local {@code itemId} (without prefix),
     * or {@code null} if unknown.
     */
    @Nullable ItemStack buildItem(String itemId);

    /**
     * Extracts the provider-local custom item ID from an existing {@link ItemStack},
     * or {@code null} if the item does not belong to this provider.
     */
    @Nullable String identifyItem(ItemStack stack);

    default boolean matchesItem(ItemStack stack, String itemId) {
        String actual = identifyItem(stack);
        return actual != null && actual.equalsIgnoreCase(itemId);
    }

    default boolean matchesPlainItems() { return false; }

    /**
     * Optional enumeration of registered provider-local item IDs (without namespace prefix)
     * for editor discovery and validation.
     */
    default Collection<String> knownItemIds() {
        return List.of();
    }
}
