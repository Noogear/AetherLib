package com.aether.gui.config;

import com.aether.config.annotation.Default;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Declarative YAML-bindable GUI item specification supporting material, amount, MiniMessage name
 * &amp; lore, enchantment glow, tooltip hiding, 1.21+ {@code item-model}, {@code custom-model-data},
 * skull texture ({@code base64:...}, {@code player:...}, or raw base64), leather/potion/map hex
 * color, item flags, and click sound.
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
        @Nullable String clickSound
) {
    public GuiItemSpec {
        amount = Math.max(1, Math.min(64, amount <= 0 ? 1 : amount));
        lore = lore != null ? List.copyOf(lore) : List.of();
        itemFlags = itemFlags != null ? List.copyOf(itemFlags) : List.of();
    }

    public static GuiItemSpec simple(String material) {
        return new GuiItemSpec(material, 1, null, List.of(), false, false, null, null, null, null, List.of(), null);
    }

    public static GuiItemSpec filler(String material) {
        return new GuiItemSpec(material, 1, " ", List.of(), false, true, null, null, null, null, List.of(), null);
    }

    public static GuiItemSpec named(String material, @Nullable String name, List<String> lore, boolean glow) {
        return new GuiItemSpec(material, 1, name, lore, glow, false, null, null, null, null, List.of(), null);
    }
}
