package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CompiledItemMatcher {
    public static final CompiledItemMatcher EMPTY = new CompiledItemMatcher(List.of());

    private final List<String> specs;
    private final Set<Material> materials = EnumSet.noneOf(Material.class);
    private final Map<Material, Set<Float>> modelData = new EnumMap<>(Material.class);
    private final Set<NamespacedKey> tags = new HashSet<>();
    private final Set<String> custom = new HashSet<>();
    private final boolean matchAll;
    private volatile Set<Material> taggedMaterials;
    private volatile CustomIds customIds;

    private CompiledItemMatcher(Collection<ItemMatcher> matchers) {
        specs = matchers.stream().filter(ItemMatcher::isValid).map(ItemMatcher::raw).toList();
        boolean all = false;
        for (ItemMatcher matcher : matchers) {
            switch (matcher.kind) {
                case ANY -> all = true;
                case MATERIAL -> {
                    if (matcher.requiredCmd == null) {
                        materials.add(matcher.material);
                    } else {
                        modelData.computeIfAbsent(matcher.material, ignored -> new HashSet<>()).add(matcher.requiredCmd);
                    }
                }
                case TAG -> tags.add(matcher.tagKey);
                case CUSTOM -> custom.add(matcher.customSpec);
                case INVALID -> { }
            }
        }
        matchAll = all;
    }

    public static CompiledItemMatcher compile(@Nullable Collection<String> specs) {
        return compileMatchers(ItemMatcher.parseAll(specs));
    }

    public static CompiledItemMatcher compileMatchers(@Nullable Collection<ItemMatcher> matchers) {
        return matchers == null || matchers.isEmpty() ? EMPTY : new CompiledItemMatcher(List.copyOf(matchers));
    }

    List<String> specs() {
        return specs;
    }

    public boolean isEmpty() {
        return specs.isEmpty();
    }

    public boolean isMatchAll() {
        return matchAll;
    }

    public boolean hasFiniteMaterialSet() {
        return !matchAll && !isEmpty() && custom.isEmpty() && modelData.isEmpty();
    }

    public @Nullable Set<Material> resolveFiniteMaterials() {
        if (!hasFiniteMaterialSet() || (!tags.isEmpty() && Bukkit.getServer() == null)) {
            return null;
        }
        Set<Material> resolved = EnumSet.noneOf(Material.class);
        resolved.addAll(materials);
        resolved.addAll(taggedMaterials());
        return resolved.isEmpty() ? null : Collections.unmodifiableSet(resolved);
    }

    public boolean matches(@Nullable Material material) {
        return material != null && !ItemComponents.isAir(material)
                && (matchAll || materials.contains(material) || taggedMaterials().contains(material));
    }

    public boolean matches(@Nullable ItemStack stack) {
        if (stack == null || ItemComponents.isAir(stack.getType())) {
            return false;
        }
        Material material = stack.getType();
        if (matches(material)) {
            return true;
        }
        Set<Float> expected = modelData.get(material);
        if (expected != null) {
            for (Float value : ItemComponents.customModelFloats(stack)) {
                if (expected.contains(value)) {
                    return true;
                }
            }
        }
        if (custom.isEmpty()) {
            return false;
        }
        var index = customIds();
        String id = CustomItemRegistry.identify(stack, index.namespaces());
        return id != null && index.ids().contains(id);
    }

    private Set<Material> taggedMaterials() {
        if (tags.isEmpty() || Bukkit.getServer() == null) {
            return Set.of();
        }
        Set<Material> known = taggedMaterials;
        if (known != null) {
            return known;
        }
        Set<Material> resolved = EnumSet.noneOf(Material.class);
        for (NamespacedKey key : tags) {
            ItemMatcher.collectTaggedMaterials(key, resolved);
        }
        taggedMaterials = resolved;
        return resolved;
    }

    private CustomIds customIds() {
        long epoch = CustomItemRegistry.epoch();
        CustomIds index = customIds;
        if (index != null && index.epoch() == epoch) {
            return index;
        }
        synchronized (this) {
            epoch = CustomItemRegistry.epoch();
            if (customIds == null || customIds.epoch() != epoch) {
                var resolved = new HashSet<String>();
                for (String id : custom) {
                    resolved.add(CustomItemRegistry.normalizeId(id));
                }
                customIds = new CustomIds(epoch, resolved, CustomItemRegistry.namespaces(resolved));
            }
            return customIds;
        }
    }

    private record CustomIds(long epoch, Set<String> ids, Set<String> namespaces) {
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof CompiledItemMatcher other && specs.equals(other.specs));
    }

    @Override
    public int hashCode() {
        return specs.hashCode();
    }

    @Override
    public String toString() {
        return "CompiledItemMatcher" + specs;
    }
}
