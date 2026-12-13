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

    private static final ItemMatcher[] NO_CRITERIA = new ItemMatcher[0];

    private final List<String> specs;
    private final Set<Material> materials = EnumSet.noneOf(Material.class);
    private final Map<Material, Set<Float>> modelData = new EnumMap<>(Material.class);
    private final Set<NamespacedKey> tags = new HashSet<>();
    private final Set<String> custom = new HashSet<>();
    private final ItemMatcher[] criteriaMatchers;
    private final boolean matchAll;
    private volatile Set<Material> taggedMaterials;
    private volatile CustomIds customIds;

    private CompiledItemMatcher(Collection<ItemMatcher> matchers) {
        specs = matchers.stream().filter(ItemMatcher::isValid).map(ItemMatcher::raw).toList();
        var structured = new java.util.ArrayList<ItemMatcher>();
        boolean all = false;
        for (ItemMatcher matcher : matchers) {
            if (!matcher.isValid()) continue;
            if (!matcher.isPlainSpec()) {
                structured.add(matcher);
                continue;
            }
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
        criteriaMatchers = structured.isEmpty() ? NO_CRITERIA : structured.toArray(ItemMatcher[]::new);
        matchAll = all;
    }

    public static CompiledItemMatcher compile(@Nullable Collection<String> specs) {
        return compileMatchers(ItemMatcher.parseAll(specs));
    }

    public static CompiledItemMatcher compileObjects(@Nullable Collection<?> specs) {
        return compileMatchers(ItemMatcher.parseObjects(specs));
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
        return !matchAll && !isEmpty() && custom.isEmpty() && modelData.isEmpty() && criteriaMatchers.length == 0;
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

    /** Returns an upper-bound finite {@link Material} set for indexing, or {@code null} when unbounded. */
    public @Nullable Set<Material> candidateMaterials() {
        if (matchAll || isEmpty() || !custom.isEmpty()) {
            return null;
        }
        Set<Material> resolved = EnumSet.noneOf(Material.class);
        resolved.addAll(materials);
        resolved.addAll(modelData.keySet());
        if (!tags.isEmpty()) {
            if (Bukkit.getServer() == null) return null;
            resolved.addAll(taggedMaterials());
        }
        for (ItemMatcher matcher : criteriaMatchers) {
            switch (matcher.kind) {
                case MATERIAL -> resolved.add(matcher.material);
                case TAG -> {
                    if (Bukkit.getServer() == null || matcher.tagKey == null) return null;
                    ItemMatcher.collectTaggedMaterials(matcher.tagKey, resolved);
                }
                default -> {
                    return null;
                }
            }
        }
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
            if (Bukkit.getServer() != null) {
                for (Float value : ItemComponents.customModelFloats(stack)) {
                    if (expected.contains(value)) {
                        return true;
                    }
                }
            } else {
                var meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
                for (Float value : expected) {
                    if (ItemCriteria.matchesCustomModelData(stack, meta, ItemCriteria.FloatRange.exact(value))) {
                        return true;
                    }
                }
            }
        }
        for (ItemMatcher matcher : criteriaMatchers) {
            if (matcher.matches(stack)) {
                return true;
            }
        }
        if (custom.isEmpty()) {
            return false;
        }
        var index = customIds();
        boolean hasMeta = stack.hasItemMeta();
        if (!hasMeta && index.explicit().length == 0) {
            return false;
        }
        if (hasMeta) {
            String id = CustomItemRegistry.identify(stack, index.namespaces());
            if (id != null && index.ids().contains(id)) return true;
        }
        for (String explicit : index.explicit()) {
            if (CustomItemRegistry.matches(stack, explicit)) return true;
        }
        return false;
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
                var explicit = new java.util.ArrayList<String>();
                for (String id : custom) {
                    String normalized = CustomItemRegistry.normalizeId(id);
                    resolved.add(normalized);
                    if (CustomItemRegistry.matchesWithoutIdentification(normalized)) explicit.add(normalized);
                }
                customIds = new CustomIds(epoch, resolved, CustomItemRegistry.namespaces(resolved), explicit.toArray(String[]::new));
            }
            return customIds;
        }
    }

    private record CustomIds(long epoch, Set<String> ids, Set<String> namespaces, String[] explicit) {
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
