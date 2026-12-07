package com.aether.runtime;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/// Resolves vanilla item and block keys where an API still needs a Material.
public final class PaperMaterials {
    private PaperMaterials() {
    }

    @SuppressWarnings("deprecation")
    public static @Nullable Material find(@Nullable String input) {
        if (input == null || input.isBlank()) return null;
        var key = NamespacedKey.fromString(input.trim().toLowerCase(Locale.ROOT));
        if (key == null || !NamespacedKey.MINECRAFT.equals(key.getNamespace())) return null;

        if (Bukkit.getServer() != null) {
            var registries = RegistryAccess.registryAccess();
            var item = registries.getRegistry(RegistryKey.ITEM).get(key);
            if (item != null) return item.asMaterial();
            var block = registries.getRegistry(RegistryKey.BLOCK).get(key);
            return block == null ? null : block.asMaterial();
        }

        // Headless validation can parse vanilla enum keys without bootstrapping Paper.
        String name = key.getKey().toUpperCase(Locale.ROOT);
        return name.startsWith("LEGACY_") ? null : Material.getMaterial(name);
    }
}
