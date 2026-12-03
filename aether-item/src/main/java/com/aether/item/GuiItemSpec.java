package com.aether.item;

import com.aether.config.annotation.Default;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative YAML-bindable item specification supporting material, amount, MiniMessage name
 * &amp; lore, enchantment glow, tooltip hiding, 1.21.4+ {@code item-model}, {@code custom-model-data},
 * skull texture ({@code base64:...}, {@code player:...}, or raw base64), leather/potion/map hex
 * color, enchantments, armor trim, item flags, and click sound.
 */
public record GuiItemSpec(
        @Nullable String material,
        @Default("1") int amount,
        @Nullable String name,
        @Nullable List<String> lore,
        @Default("false") boolean glow,
        @Default("false") boolean hideTooltip,
        @Nullable String itemModel,
        @Nullable Integer customModelData,
        @Nullable String head,
        @Nullable String color,
        @Nullable List<String> itemFlags,
        @Nullable String clickSound,
        @Nullable Map<String, Integer> enchantments,
        @Nullable String trimMaterial,
        @Nullable String trimPattern,
        @Nullable Boolean glintOverride,
        @Nullable String tooltipStyle,
        @Nullable String rarity,
        @Default("false") boolean unbreakable,
        @Nullable Integer maxStackSize,
        @Nullable Integer damage,
        @Nullable String potionType,
        @Nullable List<Float> customModelFloats,
        @Nullable List<Boolean> customModelFlags,
        @Nullable List<String> customModelStrings,
        @Nullable List<String> customModelColors,
        @Nullable List<String> bannerPatterns
) {
    public GuiItemSpec {
        amount = Math.max(1, Math.min(99, amount <= 0 ? 1 : amount));
        lore = lore != null ? List.copyOf(lore) : List.of();
        itemFlags = itemFlags != null ? List.copyOf(itemFlags) : List.of();
        enchantments = (enchantments != null && !enchantments.isEmpty())
                ? Collections.unmodifiableMap(new LinkedHashMap<>(enchantments))
                : Map.of();
        maxStackSize = maxStackSize != null ? Math.max(1, Math.min(99, maxStackSize)) : null;
        damage = damage != null ? Math.max(0, damage) : null;
        customModelFloats = customModelFloats != null ? List.copyOf(customModelFloats) : List.of();
        customModelFlags = customModelFlags != null ? List.copyOf(customModelFlags) : List.of();
        customModelStrings = customModelStrings != null ? List.copyOf(customModelStrings) : List.of();
        customModelColors = customModelColors != null ? List.copyOf(customModelColors) : List.of();
        bannerPatterns = bannerPatterns != null ? List.copyOf(bannerPatterns) : List.of();
    }

    public GuiItemSpec(
            @Nullable String material,
            int amount,
            @Nullable String name,
            @Nullable List<String> lore,
            boolean glow,
            boolean hideTooltip,
            @Nullable String itemModel,
            @Nullable Integer customModelData,
            @Nullable String head,
            @Nullable String color,
            @Nullable List<String> itemFlags,
            @Nullable String clickSound,
            @Nullable Map<String, Integer> enchantments,
            @Nullable String trimMaterial,
            @Nullable String trimPattern,
            @Nullable Boolean glintOverride,
            @Nullable String tooltipStyle,
            @Nullable String rarity,
            boolean unbreakable,
            @Nullable Integer maxStackSize,
            @Nullable Integer damage,
            @Nullable String potionType,
            @Nullable List<Float> customModelFloats,
            @Nullable List<Boolean> customModelFlags,
            @Nullable List<String> customModelStrings,
            @Nullable List<String> customModelColors
    ) {
        this(
                material, amount, name, lore, glow, hideTooltip,
                itemModel, customModelData, head, color, itemFlags, clickSound,
                enchantments, trimMaterial, trimPattern,
                glintOverride, tooltipStyle, rarity, unbreakable, maxStackSize, damage, potionType,
                customModelFloats, customModelFlags, customModelStrings, customModelColors, List.of()
        );
    }

    public GuiItemSpec(
            @Nullable String material,
            int amount,
            @Nullable String name,
            @Nullable List<String> lore,
            boolean glow,
            boolean hideTooltip,
            @Nullable String itemModel,
            @Nullable Integer customModelData,
            @Nullable String head,
            @Nullable String color,
            @Nullable List<String> itemFlags,
            @Nullable String clickSound,
            @Nullable Map<String, Integer> enchantments,
            @Nullable String trimMaterial,
            @Nullable String trimPattern
    ) {
        this(
                material, amount, name, lore, glow, hideTooltip,
                itemModel, customModelData, head, color, itemFlags, clickSound,
                enchantments, trimMaterial, trimPattern,
                null, null, null, false, null, null, null,
                List.of(), List.of(), List.of(), List.of()
        );
    }

    public static GuiItemSpec simple(String material) {
        return new GuiItemSpec(material, 1, null, List.of(), false, false, null, null, null, null, List.of(), null, Map.of(), null, null);
    }

    public static GuiItemSpec filler(String material) {
        return new GuiItemSpec(material, 1, " ", List.of(), false, true, null, null, null, null, List.of(), null, Map.of(), null, null);
    }

    public boolean hasFullCustomModelData() {
        return !customModelFloats.isEmpty() || !customModelFlags.isEmpty()
                || !customModelStrings.isEmpty() || !customModelColors.isEmpty();
    }

    public boolean isPlainMaterial() {
        return !glow && glintOverride == null && !hideTooltip && itemModel == null && customModelData == null
                && !hasFullCustomModelData() && head == null && color == null && itemFlags.isEmpty()
                && enchantments.isEmpty() && trimMaterial == null && trimPattern == null
                && tooltipStyle == null && rarity == null && !unbreakable && maxStackSize == null
                && damage == null && potionType == null && bannerPatterns.isEmpty()
                && name == null && lore.isEmpty();
    }

    public GuiItemSpec withColorIfMissing(String hexColor) {
        if (color != null && !color.isBlank()) {
            return this;
        }
        return new GuiItemSpec(material, amount, name, lore, glow, hideTooltip, itemModel, customModelData,
                head, hexColor, itemFlags, clickSound, enchantments, trimMaterial, trimPattern,
                glintOverride, tooltipStyle, rarity, unbreakable, maxStackSize, damage, potionType,
                customModelFloats, customModelFlags, customModelStrings, customModelColors, bannerPatterns);
    }

    public GuiItemSpec withFallbackIcon(@Nullable String newMaterial, @Nullable String newHead, boolean extraGlow) {
        return new GuiItemSpec(
                newMaterial, amount, name, lore, glow || extraGlow, hideTooltip, itemModel, customModelData,
                newHead, color, itemFlags, clickSound, enchantments, trimMaterial, trimPattern,
                glintOverride, tooltipStyle, rarity, unbreakable, maxStackSize, damage, potionType,
                customModelFloats, customModelFlags, customModelStrings, customModelColors, bannerPatterns
        );
    }

    public static GuiItemSpec named(String material, @Nullable String name, List<String> lore, boolean glow) {
        return new GuiItemSpec(material, 1, name, lore, glow, false, null, null, null, null, List.of(), null, Map.of(), null, null);
    }
}
