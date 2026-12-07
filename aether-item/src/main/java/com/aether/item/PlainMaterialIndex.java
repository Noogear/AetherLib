package com.aether.item;

import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;

public final class PlainMaterialIndex<E> {
    private final EnumMap<Material, E> entries = new EnumMap<>(Material.class);

    public @Nullable E get(@Nullable Material material) {
        return entries.get(material);
    }

    public void putIfPlain(@Nullable Material material, boolean hasMeta, E entry) {
        if (material != null && !hasMeta) {
            entries.putIfAbsent(material, entry);
        }
    }

    public void remove(@Nullable Material material, E expected) {
        if (material != null) {
            entries.remove(material, expected);
        }
    }

    public void clear() {
        entries.clear();
    }
}
