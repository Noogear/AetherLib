package com.aether.item;

import com.aether.runtime.PaperMaterials;
import org.bukkit.Bukkit;
import org.bukkit.Fluid;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.tag.TagKey;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Unified declarative item matcher supporting:
 * <ul>
 *   <li>{@code *} — matches any non-air item</li>
 *   <li>{@code DIAMOND_SWORD} / {@code minecraft:diamond_sword} — vanilla {@link Material}</li>
 *   <li>{@code #logs} / {@code #minecraft:planks} — Bukkit item/block {@link Tag}</li>
 *   <li>{@code craftengine:<id>} / {@code ce:<id>} — via {@link CustomItemRegistry}</li>
 *   <li>{@code material@cmd} (e.g. {@code PAPER@1001}) — material with specific float CustomModelData</li>
 * </ul>
 */
public final class ItemMatcher {

    private static final Set<String> CRITERIA_KEYS = Set.of(
            "ignore-meta", "enchants", "enchantments", "potion", "durability", "custom-model-data", "item-model");

    private final String raw;
    final Kind kind;
    final @Nullable Material material;
    final @Nullable NamespacedKey tagKey;
    final @Nullable String customSpec;
    final @Nullable Float requiredCmd;
    final ItemCriteria criteria;

    enum Kind {
        ANY,
        MATERIAL,
        TAG,
        CUSTOM,
        INVALID
    }

    private ItemMatcher(
            String raw,
            Kind kind,
            @Nullable Material material,
            @Nullable NamespacedKey tagKey,
            @Nullable String customSpec,
            @Nullable Float requiredCmd,
            ItemCriteria criteria
    ) {
        this.raw = raw;
        this.kind = kind;
        this.material = material;
        this.tagKey = tagKey;
        this.customSpec = customSpec;
        this.requiredCmd = requiredCmd;
        this.criteria = criteria;
    }

    public static ItemMatcher parse(@Nullable String spec) {
        if (spec == null || spec.isBlank()) {
            return new ItemMatcher("", Kind.INVALID, null, null, null, null, ItemCriteria.ANY_META);
        }
        String trimmed = spec.trim();
        if ("*".equals(trimmed) || "ALL".equalsIgnoreCase(trimmed)) {
            return new ItemMatcher(trimmed, Kind.ANY, null, null, null, null, ItemCriteria.ANY_META);
        }
        if (trimmed.startsWith("#")) {
            NamespacedKey key = NamespacedKey.fromString(trimmed.substring(1).trim().toLowerCase(Locale.ROOT));
            return key != null
                    ? new ItemMatcher(trimmed, Kind.TAG, null, key, null, null, ItemCriteria.ANY_META)
                    : new ItemMatcher(trimmed, Kind.INVALID, null, null, null, null, ItemCriteria.ANY_META);
        }
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("model:") && trimmed.length() > 6) {
            String modelKey = trimmed.substring(6).trim();
            if (!modelKey.isEmpty()) {
                var modelCriteria = new ItemCriteria(true, Map.of(), null, null, null, modelKey);
                return new ItemMatcher(trimmed, Kind.ANY, null, null, null, null, modelCriteria);
            }
        }
        int hashIdx = trimmed.indexOf('#');
        if (hashIdx > 0 && hashIdx < trimmed.length() - 1) {
            String matPart = trimmed.substring(0, hashIdx).trim();
            String modelKey = trimmed.substring(hashIdx + 1).trim();
            Material mat = PaperMaterials.find(matPart);
            if (mat != null && !modelKey.isEmpty()) {
                var modelCriteria = new ItemCriteria(true, Map.of(), null, null, null, modelKey);
                return new ItemMatcher(trimmed, Kind.MATERIAL, mat, null, null, null, modelCriteria);
            }
        }
        if (CustomItemRegistry.hasPrefix(trimmed)) {
            return new ItemMatcher(trimmed, Kind.CUSTOM, null, null, trimmed, null, ItemCriteria.ANY_META);
        }
        Float cmd = null;
        String matPart = trimmed;
        int atIdx = trimmed.lastIndexOf('@');
        if (atIdx > 0 && atIdx < trimmed.length() - 1) {
            try {
                cmd = Float.parseFloat(trimmed.substring(atIdx + 1).trim());
                if (!Float.isFinite(cmd)) {
                    return new ItemMatcher(trimmed, Kind.INVALID, null, null, null, null, ItemCriteria.ANY_META);
                }
                matPart = trimmed.substring(0, atIdx).trim();
            } catch (NumberFormatException ignored) {
            }
        }
        Material mat = PaperMaterials.find(matPart);
        if (mat != null) {
            return new ItemMatcher(trimmed, Kind.MATERIAL, mat, null, null, cmd, ItemCriteria.ANY_META);
        }
        if (LocalItemPriceTable.isCustomId(trimmed)) {
            int colon = trimmed.indexOf(':');
            String suffix = trimmed.substring(colon + 1);
            boolean legacyData = suffix.chars().allMatch(Character::isDigit)
                    && PaperMaterials.find(trimmed.substring(0, colon)) != null;
            if (!legacyData) {
                return new ItemMatcher(trimmed, Kind.CUSTOM, null, null, trimmed, null, ItemCriteria.ANY_META);
            }
        }
        return new ItemMatcher(trimmed, Kind.INVALID, null, null, null, null, ItemCriteria.ANY_META);
    }

    public static ItemMatcher of(@Nullable String baseSpec, @Nullable ItemCriteria criteria) {
        ItemMatcher base = parse(baseSpec);
        if (!base.isValid()) return base;
        ItemCriteria effective = criteria != null ? criteria : ItemCriteria.ANY_META;
        if (effective.isUnconstrained()) return base;
        return new ItemMatcher(base.raw + effective, base.kind, base.material, base.tagKey,
                base.customSpec, base.requiredCmd, effective);
    }

    public static ItemMatcher parseObject(@Nullable Object raw) {
        if (raw == null) {
            return new ItemMatcher("", Kind.INVALID, null, null, null, null, ItemCriteria.ANY_META);
        }
        if (raw instanceof ItemMatcher existing) {
            return existing;
        }
        if (raw instanceof String spec) {
            return parse(spec);
        }
        if (raw instanceof ConfigurationSection section) {
            return parseObject(section.getValues(false));
        }
        if (raw instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                return new ItemMatcher("", Kind.INVALID, null, null, null, null, ItemCriteria.ANY_META);
            }
            Object baseRaw = map.containsKey("item") ? map.get("item")
                    : map.containsKey("material") ? map.get("material")
                    : map.get("id");
            boolean hasCriteria = false;
            for (Object key : map.keySet()) {
                if (CRITERIA_KEYS.contains(String.valueOf(key))) {
                    hasCriteria = true;
                    break;
                }
            }
            if (baseRaw == null && !hasCriteria) {
                return new ItemMatcher(map.toString(), Kind.INVALID, null, null, null, null, ItemCriteria.ANY_META);
            }
            ItemMatcher base = parse(baseRaw == null ? "*" : String.valueOf(baseRaw));
            if (!base.isValid()) return base;
            ItemCriteria criteria;
            try {
                criteria = ItemCriteria.parseMap(map);
            } catch (IllegalArgumentException invalid) {
                return new ItemMatcher(map.toString(), Kind.INVALID, null, null, null, null, ItemCriteria.ANY_META);
            }
            return criteria.isUnconstrained() ? base : new ItemMatcher(
                    base.raw + criteria, base.kind, base.material, base.tagKey, base.customSpec, base.requiredCmd, criteria);
        }
        return parse(String.valueOf(raw));
    }

    public static List<ItemMatcher> parseObjects(@Nullable Collection<?> specs) {
        if (specs == null || specs.isEmpty()) {
            return List.of();
        }
        List<ItemMatcher> out = new ArrayList<>(specs.size());
        for (Object s : specs) {
            if (s != null) {
                ItemMatcher m = parseObject(s);
                if (m.isValid()) {
                    out.add(m);
                }
            }
        }
        return List.copyOf(out);
    }

    public static List<ItemMatcher> parseAll(@Nullable Collection<String> specs) {
        if (specs == null || specs.isEmpty()) {
            return List.of();
        }
        List<ItemMatcher> out = new ArrayList<>(specs.size());
        for (String s : specs) {
            if (s != null && !s.isBlank()) {
                ItemMatcher m = parse(s);
                if (m.isValid()) {
                    out.add(m);
                }
            }
        }
        return List.copyOf(out);
    }

    public boolean isValid() {
        return kind != Kind.INVALID;
    }

    public String raw() {
        return raw;
    }

    public ItemCriteria criteria() {
        return criteria;
    }

    boolean isPlainSpec() {
        return criteria.isUnconstrained();
    }

    public boolean matches(@Nullable ItemStack stack) {
        if (stack == null || ItemComponents.isAir(stack.getType())) {
            return false;
        }
        boolean baseMatches = switch (kind) {
            case ANY -> true;
            case MATERIAL -> stack.getType() == material
                    && (requiredCmd == null || ItemCriteria.matchesCustomModelData(
                            stack, stack.hasItemMeta() ? stack.getItemMeta() : null, ItemCriteria.FloatRange.exact(requiredCmd)));
            case TAG -> matchesTag(stack.getType());
            case CUSTOM -> CustomItemRegistry.matches(stack, customSpec);
            case INVALID -> false;
        };
        return baseMatches && criteria.matches(stack);
    }

    private volatile @Nullable java.util.Set<Material> taggedMaterials;

    private boolean matchesTag(Material mat) {
        if (tagKey == null || Bukkit.getServer() == null) {
            return false;
        }
        var cached = taggedMaterials;
        if (cached == null) {
            var resolved = java.util.EnumSet.noneOf(Material.class);
            collectTaggedMaterials(tagKey, resolved);
            taggedMaterials = cached = resolved;
        }
        return cached.contains(mat);
    }

    static void collectTaggedMaterials(NamespacedKey key, java.util.Set<Material> target) {
        var access = RegistryAccess.registryAccess();
        var items = access.getRegistry(RegistryKey.ITEM);
        var itemTag = TagKey.create(RegistryKey.ITEM, key);
        if (items.hasTag(itemTag)) {
            for (var entry : items.getTag(itemTag)) {
                var type = items.get(entry);
                if (type != null && type.asMaterial() != null) {
                    target.add(type.asMaterial());
                }
            }
        }
        var blocks = access.getRegistry(RegistryKey.BLOCK);
        var blockTag = TagKey.create(RegistryKey.BLOCK, key);
        if (blocks.hasTag(blockTag)) {
            for (var entry : blocks.getTag(blockTag)) {
                var type = blocks.get(entry);
                if (type != null && type.asMaterial() != null) {
                    target.add(type.asMaterial());
                }
            }
        }
    }

    public static Set<Fluid> collectTaggedFluids(@Nullable String tagSpec) {
        if (tagSpec == null || tagSpec.isBlank() || Bukkit.getServer() == null) {
            return Set.of();
        }
        String cleaned = tagSpec.trim();
        if (cleaned.startsWith("#")) {
            cleaned = cleaned.substring(1).trim();
        }
        NamespacedKey key = NamespacedKey.fromString(cleaned.toLowerCase(Locale.ROOT));
        if (key == null) {
            return Set.of();
        }
        var fluids = RegistryAccess.registryAccess().getRegistry(RegistryKey.FLUID);
        var tag = TagKey.create(RegistryKey.FLUID, key);
        if (!fluids.hasTag(tag)) {
            return Set.of();
        }
        Set<Fluid> resolved = new LinkedHashSet<>();
        for (var entry : fluids.getTag(tag)) {
            Fluid fluid = fluids.get(entry);
            if (fluid != null) {
                resolved.add(fluid);
            }
        }
        return resolved.isEmpty() ? Set.of() : Set.copyOf(resolved);
    }

    @Override
    public String toString() {
        return raw;
    }

    /**
     * Zero-copy metadata-aware O(1) item filter backed by {@link CompiledItemMatcher} and {@link ItemComponents}.
     */
    public record ItemFilter(
            CompiledItemMatcher whitelist,
            CompiledItemMatcher blacklist,
            boolean skipNamedItems,
            boolean skipEnchantedItems,
            boolean skipLoreItems,
            boolean skipCustomItems
    ) {
        public static final ItemFilter ALLOW_ALL = new ItemFilter(
                CompiledItemMatcher.EMPTY, CompiledItemMatcher.EMPTY, false, false, false, false);

        public ItemFilter {
            whitelist = whitelist != null ? whitelist : CompiledItemMatcher.EMPTY;
            blacklist = blacklist != null ? blacklist : CompiledItemMatcher.EMPTY;
        }

        public static ItemFilter of(
                @Nullable Collection<String> whitelistSpecs,
                @Nullable Collection<String> blacklistSpecs,
                boolean skipNamedItems,
                boolean skipEnchantedItems,
                boolean skipLoreItems,
                boolean skipCustomItems
        ) {
            return new ItemFilter(
                    CompiledItemMatcher.compile(whitelistSpecs),
                    CompiledItemMatcher.compile(blacklistSpecs),
                    skipNamedItems,
                    skipEnchantedItems,
                    skipLoreItems,
                    skipCustomItems
            );
        }

        public boolean isAllowed(@Nullable ItemStack stack) {
            return (whitelist.isEmpty() || whitelist.matches(stack))
                    && !blacklist.matches(stack)
                    && ItemComponents.passesSafetyGuards(stack, skipNamedItems, skipEnchantedItems,
                            skipLoreItems, skipCustomItems);
        }
    }

    public static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "minecraft:air";
        String customId = CustomItemRegistry.identify(stack);
        return customId == null ? RegistryKeys.material(stack.getType()) : customId;
    }

    public static ItemStack item(String id) {
        if (CustomItemRegistry.hasPrefix(id)) return CustomItemRegistry.build(id);
        Material material = Material.matchMaterial(id);
        return material == null || !material.isItem() || material.isAir() ? null : new ItemStack(material);
    }

}
