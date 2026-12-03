package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Unified declarative item matcher supporting:
 * <ul>
 *   <li>{@code *} — matches any non-air item</li>
 *   <li>{@code DIAMOND_SWORD} / {@code minecraft:diamond_sword} — vanilla {@link Material}</li>
 *   <li>{@code #logs} / {@code #minecraft:planks} — Bukkit item/block {@link Tag}</li>
 *   <li>{@code craftengine:<id>} / {@code ce:<id>} / {@code itemsadder:<id>} / {@code nexo:<id>} / {@code oraxen:<id>} — via {@link CustomItemRegistry}</li>
 *   <li>{@code material@cmd} (e.g. {@code PAPER@1001}) — material with specific float CustomModelData</li>
 * </ul>
 */
public final class ItemMatcher {

    private final String raw;
    private final Kind kind;
    private final @Nullable Material material;
    private final @Nullable NamespacedKey tagKey;
    private final @Nullable String customSpec;
    private final @Nullable Float requiredCmd;

    private enum Kind {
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
            @Nullable Float requiredCmd
    ) {
        this.raw = raw;
        this.kind = kind;
        this.material = material;
        this.tagKey = tagKey;
        this.customSpec = customSpec;
        this.requiredCmd = requiredCmd;
    }

    public static ItemMatcher parse(@Nullable String spec) {
        if (spec == null || spec.isBlank()) {
            return new ItemMatcher("", Kind.INVALID, null, null, null, null);
        }
        String trimmed = spec.trim();
        if ("*".equals(trimmed) || "ALL".equalsIgnoreCase(trimmed)) {
            return new ItemMatcher(trimmed, Kind.ANY, null, null, null, null);
        }
        if (trimmed.startsWith("#")) {
            NamespacedKey key = NamespacedKey.fromString(trimmed.substring(1).trim().toLowerCase(Locale.ROOT));
            return key != null
                    ? new ItemMatcher(trimmed, Kind.TAG, null, key, null, null)
                    : new ItemMatcher(trimmed, Kind.INVALID, null, null, null, null);
        }
        if (CustomItemRegistry.hasPrefix(trimmed)) {
            return new ItemMatcher(trimmed, Kind.CUSTOM, null, null, trimmed, null);
        }
        Float cmd = null;
        String matPart = trimmed;
        int atIdx = trimmed.lastIndexOf('@');
        if (atIdx > 0 && atIdx < trimmed.length() - 1) {
            try {
                cmd = Float.parseFloat(trimmed.substring(atIdx + 1).trim());
                matPart = trimmed.substring(0, atIdx).trim();
            } catch (NumberFormatException ignored) {
            }
        }
        Material mat = Material.matchMaterial(matPart);
        if (mat != null) {
            return new ItemMatcher(trimmed, Kind.MATERIAL, mat, null, null, cmd);
        }
        return new ItemMatcher(trimmed, Kind.INVALID, null, null, null, null);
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

    public static boolean matchesAny(@Nullable ItemStack stack, Collection<ItemMatcher> matchers) {
        if (stack == null || stack.getType().isAir() || matchers == null || matchers.isEmpty()) {
            return false;
        }
        for (ItemMatcher m : matchers) {
            if (m.matches(stack)) {
                return true;
            }
        }
        return false;
    }

    public boolean isValid() {
        return kind != Kind.INVALID;
    }

    public String raw() {
        return raw;
    }

    public boolean matches(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        return switch (kind) {
            case ANY -> true;
            case MATERIAL -> {
                if (stack.getType() != material) {
                    yield false;
                }
                if (requiredCmd != null) {
                    ItemMeta meta = stack.getItemMeta();
                    if (meta == null) {
                        yield false;
                    }
                    List<Float> floats = meta.getCustomModelDataComponent().getFloats();
                    yield floats.contains(requiredCmd);
                }
                yield true;
            }
            case TAG -> matchesTag(stack.getType());
            case CUSTOM -> CustomItemRegistry.matches(stack, customSpec);
            case INVALID -> false;
        };
    }

    private boolean matchesTag(Material mat) {
        if (tagKey == null || Bukkit.getServer() == null) {
            return false;
        }
        Tag<Material> itemTag = Bukkit.getTag(Tag.REGISTRY_ITEMS, tagKey, Material.class);
        if (itemTag != null && itemTag.isTagged(mat)) {
            return true;
        }
        Tag<Material> blockTag = Bukkit.getTag(Tag.REGISTRY_BLOCKS, tagKey, Material.class);
        return blockTag != null && blockTag.isTagged(mat);
    }

    @Override
    public String toString() {
        return raw;
    }

    /**
     * Metadata-aware item filter shared across auto-sell, pet equip guards, and storage filters.
     */
    public record ItemFilter(
            List<ItemMatcher> whitelist,
            List<ItemMatcher> blacklist,
            boolean skipNamedItems,
            boolean skipEnchantedItems,
            boolean skipLoreItems,
            boolean skipCustomItems
    ) {
        public static final ItemFilter ALLOW_ALL = new ItemFilter(List.of(), List.of(), false, false, false, false);

        public ItemFilter {
            whitelist = whitelist != null ? List.copyOf(whitelist) : List.of();
            blacklist = blacklist != null ? List.copyOf(blacklist) : List.of();
        }

        public boolean isAllowed(@Nullable ItemStack stack) {
            if (stack == null || stack.getType().isAir()) {
                return false;
            }
            if (!whitelist.isEmpty() && !matchesAny(stack, whitelist)) {
                return false;
            }
            if (!blacklist.isEmpty() && matchesAny(stack, blacklist)) {
                return false;
            }
            if (!skipNamedItems && !skipEnchantedItems && !skipLoreItems && !skipCustomItems) {
                return true;
            }
            if (!stack.hasItemMeta()) {
                return true;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return true;
            }
            if (skipNamedItems && (meta.hasCustomName() || meta.hasItemName())) {
                return false;
            }
            if (skipEnchantedItems && (meta.hasEnchants()
                    || (meta instanceof EnchantmentStorageMeta storage && storage.hasStoredEnchants()))) {
                return false;
            }
            if (skipLoreItems && meta.hasLore()) {
                return false;
            }
            if (skipCustomItems && hasCustomItemData(meta)) {
                return false;
            }
            return true;
        }

        public static boolean hasCustomItemData(ItemMeta meta) {
            if (meta.hasItemModel() || !meta.getPersistentDataContainer().getKeys().isEmpty()) {
                return true;
            }
            var cmd = meta.getCustomModelDataComponent();
            return !cmd.getFloats().isEmpty()
                    || !cmd.getFlags().isEmpty()
                    || !cmd.getStrings().isEmpty()
                    || !cmd.getColors().isEmpty();
        }
    }
}
