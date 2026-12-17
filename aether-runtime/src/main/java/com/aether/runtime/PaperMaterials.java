package com.aether.runtime;

import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/// Resolves vanilla item and block keys where an API still needs a Material.
public final class PaperMaterials {
    private PaperMaterials() {
    }

    public static @Nullable Material find(@Nullable String input) {
        if (input == null || input.isBlank()) return null;
        var key = NamespacedKey.fromString(input.trim().toLowerCase(Locale.ROOT));
        return fromKey(key);
    }

    public static @Nullable Material fromKey(@Nullable Key key) {
        if (key == null || !NamespacedKey.MINECRAFT.equals(key.namespace())) return null;
        if (Bukkit.getServer() != null) {
            NamespacedKey nk = key instanceof NamespacedKey existing ? existing : NamespacedKey.minecraft(key.value());
            return Registry.MATERIAL.get(nk);
        }
        // Headless validation can parse vanilla enum keys without bootstrapping Paper.
        String name = key.value().toUpperCase(Locale.ROOT);
        return name.startsWith("LEGACY_") ? null : Material.getMaterial(name);
    }

    /**
     * Checks whether a block material exposes a vanilla right-click interaction.
     * Paper 26.3 deprecated {@code BlockType#isInteractable()} without a stateless replacement.
     */
    @SuppressWarnings("deprecation")
    public static boolean isInteractable(@Nullable Material material) {
        if (material == null || !material.isBlock()) return false;
        var blockType = material.asBlockType();
        return blockType != null && blockType.isInteractable();
    }
}
