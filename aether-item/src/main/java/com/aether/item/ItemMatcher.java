package com.aether.item;

import com.aether.runtime.PaperMaterials;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.tag.TagKey;
import org.bukkit.inventory.ItemStack;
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
    final Kind kind;
    final @Nullable Material material;
    final @Nullable NamespacedKey tagKey;
    final @Nullable String customSpec;
    final @Nullable Float requiredCmd;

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
                if (!Float.isFinite(cmd)) {
                    return new ItemMatcher(trimmed, Kind.INVALID, null, null, null, null);
                }
                matPart = trimmed.substring(0, atIdx).trim();
            } catch (NumberFormatException ignored) {
            }
        }
        Material mat = PaperMaterials.find(matPart);
        if (mat != null) {
            return new ItemMatcher(trimmed, Kind.MATERIAL, mat, null, null, cmd);
        }
        if (LocalItemPriceTable.isCustomId(trimmed)) {
            int colon = trimmed.indexOf(':');
            String suffix = trimmed.substring(colon + 1);
            boolean legacyData = suffix.chars().allMatch(Character::isDigit)
                    && PaperMaterials.find(trimmed.substring(0, colon)) != null;
            if (!legacyData) {
                return new ItemMatcher(trimmed, Kind.CUSTOM, null, null, trimmed, null);
            }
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

    public boolean isValid() {
        return kind != Kind.INVALID;
    }

    public String raw() {
        return raw;
    }

    public boolean matches(@Nullable ItemStack stack) {
        if (stack == null || ItemComponents.isAir(stack.getType())) {
            return false;
        }
        return switch (kind) {
            case ANY -> true;
            case MATERIAL -> stack.getType() == material
                    && (requiredCmd == null || ItemComponents.hasFloatCustomModelData(stack, requiredCmd));
            case TAG -> matchesTag(stack.getType());
            case CUSTOM -> CustomItemRegistry.matches(stack, customSpec);
            case INVALID -> false;
        };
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
}
