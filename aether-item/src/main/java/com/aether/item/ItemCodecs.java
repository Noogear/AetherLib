package com.aether.item;

import com.aether.config.codec.ConfigCodec;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bidirectional {@link ConfigCodec} and section parser for {@link GuiItemSpec}.
 * <p>
 * Requires {@code aether-config-core} on the runtime classpath when referenced.
 */
public final class ItemCodecs {

    private ItemCodecs() {
    }

    public static final ConfigCodec<GuiItemSpec> GUI_ITEM_SPEC = ConfigCodec.of(
            val -> {
                if (val.node() instanceof ConfigNode.ScalarNode) {
                    String raw = val.asString("STONE");
                    if (raw != null && raw.trim().toLowerCase(Locale.ROOT).startsWith("head:")) {
                        String head = blankToNull(raw.trim().substring("head:".length()));
                        return new GuiItemSpec(
                                "PLAYER_HEAD", 1, null, List.of(), false, false,
                                null, null, head, null, List.of(), null, Map.of(), null, null
                        );
                    }
                    return GuiItemSpec.simple(raw != null && !raw.isBlank() ? raw.trim() : "STONE");
                }
                return parseGuiItemSpec(val.asSection());
            },
            (spec, ctx) -> encodeGuiItemSpec(spec)
    );

    public static GuiItemSpec parseGuiItemSpec(ConfigSection sec) {
        String material = blankToNull(sec.getString("material", null));
        int amount = sec.getInt("amount", 1);
        String name = sec.has("name") ? sec.getString("name", null) : null;
        List<String> lore = sec.has("lore") ? sec.getStringList("lore") : List.of();
        boolean glow = sec.getBoolean("glow", false);
        boolean hideTooltip = sec.getBoolean("hide-tooltip", false);
        String itemModel = blankToNull(sec.getString("item-model", null));
        Integer cmd = sec.has("custom-model-data") ? sec.getInt("custom-model-data", 0) : null;

        String head = blankToNull(sec.getString("head", null));
        if (head == null) {
            head = blankToNull(sec.getString("skull", null));
        }
        if (head == null) {
            head = blankToNull(sec.getString("skin", null));
        }
        if (material != null && material.toLowerCase(Locale.ROOT).startsWith("head:")) {
            if (head == null) {
                head = blankToNull(material.substring("head:".length()));
            }
            material = "PLAYER_HEAD";
        } else if (material == null && head != null) {
            material = "PLAYER_HEAD";
        }

        String color = blankToNull(sec.getString("color", null));
        List<String> flags = sec.has("flags")
                ? sec.getStringList("flags")
                : (sec.has("item-flags") ? sec.getStringList("item-flags") : List.of());
        String clickSound = blankToNull(sec.getString("click-sound", null));

        Map<String, Integer> enchantments = new LinkedHashMap<>();
        if (sec.has("enchantments")) {
            ConfigSection enchSec = sec.section("enchantments");
            for (String key : enchSec.keys()) {
                if (key != null && !key.isBlank()) {
                    enchantments.put(key.trim().toLowerCase(Locale.ROOT), Math.max(1, enchSec.getInt(key, 1)));
                }
            }
        }

        String trimMaterial = blankToNull(sec.getString("trim-material", null));
        String trimPattern = blankToNull(sec.getString("trim-pattern", null));
        if ((trimMaterial == null || trimPattern == null) && sec.has("trim")) {
            ConfigSection trimSec = sec.section("trim");
            if (trimMaterial == null) {
                trimMaterial = blankToNull(trimSec.getString("material", null));
            }
            if (trimPattern == null) {
                trimPattern = blankToNull(trimSec.getString("pattern", null));
            }
        }

        return new GuiItemSpec(
                material, amount, name, lore, glow, hideTooltip,
                itemModel, cmd, head, color, flags, clickSound,
                enchantments, trimMaterial, trimPattern
        );
    }

    public static ConfigNode encodeGuiItemSpec(GuiItemSpec spec) {
        List<ConfigNode.MapEntry> entries = new ArrayList<>();
        entries.add(ConfigNode.MapEntry.of("material", ConfigNode.ScalarNode.of(spec.material() != null ? spec.material() : "STONE")));
        if (spec.amount() > 1) {
            entries.add(ConfigNode.MapEntry.of("amount", ConfigNode.ScalarNode.of(spec.amount())));
        }
        if (spec.glow()) {
            entries.add(ConfigNode.MapEntry.of("glow", ConfigNode.ScalarNode.of(true)));
        }
        if (spec.hideTooltip()) {
            entries.add(ConfigNode.MapEntry.of("hide-tooltip", ConfigNode.ScalarNode.of(true)));
        }
        if (spec.itemModel() != null && !spec.itemModel().isBlank()) {
            entries.add(ConfigNode.MapEntry.of("item-model", ConfigNode.ScalarNode.of(spec.itemModel())));
        }
        if (spec.customModelData() != null && spec.customModelData() > 0) {
            entries.add(ConfigNode.MapEntry.of("custom-model-data", ConfigNode.ScalarNode.of(spec.customModelData())));
        }
        if (spec.color() != null && !spec.color().isBlank()) {
            entries.add(ConfigNode.MapEntry.of("color", ConfigNode.ScalarNode.of(spec.color())));
        }
        if (spec.name() != null) {
            entries.add(ConfigNode.MapEntry.of("name", ConfigNode.ScalarNode.of(spec.name())));
        }
        if (!spec.lore().isEmpty()) {
            List<ConfigNode> loreNodes = spec.lore().stream()
                    .<ConfigNode>map(ConfigNode.ScalarNode::of)
                    .toList();
            entries.add(ConfigNode.MapEntry.of("lore", ConfigNode.ListNode.of(loreNodes)));
        }
        if (spec.head() != null && !spec.head().isBlank()) {
            entries.add(ConfigNode.MapEntry.of("head", ConfigNode.ScalarNode.of(spec.head())));
        }
        if (!spec.itemFlags().isEmpty()) {
            List<ConfigNode> flagNodes = spec.itemFlags().stream()
                    .<ConfigNode>map(ConfigNode.ScalarNode::of)
                    .toList();
            entries.add(ConfigNode.MapEntry.of("item-flags", ConfigNode.ListNode.of(flagNodes)));
        }
        if (spec.clickSound() != null && !spec.clickSound().isBlank()) {
            entries.add(ConfigNode.MapEntry.of("click-sound", ConfigNode.ScalarNode.of(spec.clickSound())));
        }
        if (!spec.enchantments().isEmpty()) {
            List<ConfigNode.MapEntry> enchEntries = new ArrayList<>(spec.enchantments().size());
            spec.enchantments().forEach((k, lvl) ->
                    enchEntries.add(ConfigNode.MapEntry.of(k, ConfigNode.ScalarNode.of(lvl)))
            );
            entries.add(ConfigNode.MapEntry.of("enchantments", ConfigNode.MapNode.ofEntries(enchEntries)));
        }
        if (spec.trimMaterial() != null && spec.trimPattern() != null) {
            entries.add(ConfigNode.MapEntry.of("trim", ConfigNode.MapNode.ofEntries(List.of(
                    ConfigNode.MapEntry.of("material", ConfigNode.ScalarNode.of(spec.trimMaterial())),
                    ConfigNode.MapEntry.of("pattern", ConfigNode.ScalarNode.of(spec.trimPattern()))
            ))));
        }
        return ConfigNode.MapNode.ofEntries(entries);
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
