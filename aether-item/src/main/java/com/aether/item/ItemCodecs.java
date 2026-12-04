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
                                null, null, head, null, List.of(), null,
                                Map.of(), null, null, null, null, null, false, null, null, null,
                                List.of(), List.of(), List.of(), List.of(), List.of()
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
        Integer cmd = null;
        List<Float> cmdFloats = List.of();
        List<Boolean> cmdFlags = List.of();
        List<String> cmdStrings = List.of();
        List<String> cmdColors = List.of();
        if (sec.has("custom-model-data")) {
            ConfigNode cmdNode = sec.node().child("custom-model-data");
            if (cmdNode instanceof ConfigNode.MapNode) {
                ConfigSection cmdSec = sec.section("custom-model-data");
                if (cmdSec.has("floats")) {
                    cmdFloats = parseFloatList(cmdSec.node().child("floats"));
                }
                if (cmdSec.has("flags")) {
                    cmdFlags = parseBoolList(cmdSec.node().child("flags"));
                }
                if (cmdSec.has("strings")) {
                    cmdStrings = cmdSec.getStringList("strings");
                }
                if (cmdSec.has("colors")) {
                    cmdColors = cmdSec.getStringList("colors");
                }
            } else {
                cmd = sec.getInt("custom-model-data", 0);
            }
        }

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

        Boolean glintOverride = sec.has("glint-override") ? sec.getBoolean("glint-override", false) : null;
        String tooltipStyle = blankToNull(sec.getString("tooltip-style", null));
        String rarity = blankToNull(sec.getString("rarity", null));
        boolean unbreakable = sec.getBoolean("unbreakable", false);
        Integer maxStackSize = sec.has("max-stack-size") ? sec.getInt("max-stack-size", 64) : null;
        Integer damage = sec.has("damage") ? sec.getInt("damage", 0) : null;
        String potionType = blankToNull(sec.getString("potion-type", null));
        List<String> bannerPatterns = sec.has("banner-patterns") ? sec.getStringList("banner-patterns") : List.of();

        return new GuiItemSpec(
                material, amount, name, lore, glow, hideTooltip,
                itemModel, cmd, head, color, flags, clickSound,
                enchantments, trimMaterial, trimPattern,
                glintOverride, tooltipStyle, rarity, unbreakable, maxStackSize, damage, potionType,
                cmdFloats, cmdFlags, cmdStrings, cmdColors, bannerPatterns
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
        if (spec.hasFullCustomModelData()) {
            List<ConfigNode.MapEntry> cmdEntries = new ArrayList<>();
            if (!spec.customModelFloats().isEmpty()) {
                cmdEntries.add(ConfigNode.MapEntry.of("floats", ConfigNode.ListNode.of(
                        spec.customModelFloats().stream().<ConfigNode>map(ConfigNode.ScalarNode::of).toList())));
            }
            if (!spec.customModelFlags().isEmpty()) {
                cmdEntries.add(ConfigNode.MapEntry.of("flags", ConfigNode.ListNode.of(
                        spec.customModelFlags().stream().<ConfigNode>map(ConfigNode.ScalarNode::of).toList())));
            }
            if (!spec.customModelStrings().isEmpty()) {
                cmdEntries.add(ConfigNode.MapEntry.of("strings", ConfigNode.ListNode.of(
                        spec.customModelStrings().stream().<ConfigNode>map(ConfigNode.ScalarNode::of).toList())));
            }
            if (!spec.customModelColors().isEmpty()) {
                cmdEntries.add(ConfigNode.MapEntry.of("colors", ConfigNode.ListNode.of(
                        spec.customModelColors().stream().<ConfigNode>map(ConfigNode.ScalarNode::of).toList())));
            }
            entries.add(ConfigNode.MapEntry.of("custom-model-data", ConfigNode.MapNode.ofEntries(cmdEntries)));
        } else if (spec.customModelData() != null && spec.customModelData() > 0) {
            entries.add(ConfigNode.MapEntry.of("custom-model-data", ConfigNode.ScalarNode.of(spec.customModelData())));
        }
        if (spec.glintOverride() != null) {
            entries.add(ConfigNode.MapEntry.of("glint-override", ConfigNode.ScalarNode.of(spec.glintOverride())));
        }
        if (spec.tooltipStyle() != null && !spec.tooltipStyle().isBlank()) {
            entries.add(ConfigNode.MapEntry.of("tooltip-style", ConfigNode.ScalarNode.of(spec.tooltipStyle())));
        }
        if (spec.rarity() != null && !spec.rarity().isBlank()) {
            entries.add(ConfigNode.MapEntry.of("rarity", ConfigNode.ScalarNode.of(spec.rarity())));
        }
        if (spec.unbreakable()) {
            entries.add(ConfigNode.MapEntry.of("unbreakable", ConfigNode.ScalarNode.of(true)));
        }
        if (spec.maxStackSize() != null) {
            entries.add(ConfigNode.MapEntry.of("max-stack-size", ConfigNode.ScalarNode.of(spec.maxStackSize())));
        }
        if (spec.damage() != null && spec.damage() > 0) {
            entries.add(ConfigNode.MapEntry.of("damage", ConfigNode.ScalarNode.of(spec.damage())));
        }
        if (spec.potionType() != null && !spec.potionType().isBlank()) {
            entries.add(ConfigNode.MapEntry.of("potion-type", ConfigNode.ScalarNode.of(spec.potionType())));
        }
        if (!spec.bannerPatterns().isEmpty()) {
            List<ConfigNode> patNodes = spec.bannerPatterns().stream()
                    .<ConfigNode>map(ConfigNode.ScalarNode::of)
                    .toList();
            entries.add(ConfigNode.MapEntry.of("banner-patterns", ConfigNode.ListNode.of(patNodes)));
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

    private static List<Float> parseFloatList(@Nullable ConfigNode node) {
        if (!(node instanceof ConfigNode.ListNode list)) {
            return List.of();
        }
        List<Float> out = new ArrayList<>(list.elements().size());
        for (ConfigNode el : list.elements()) {
            Object raw = el.rawValue();
            if (raw instanceof Number n) {
                out.add(n.floatValue());
            } else if (raw != null) {
                try { out.add(Float.parseFloat(String.valueOf(raw).trim())); } catch (NumberFormatException ignored) {}
            }
        }
        return List.copyOf(out);
    }

    private static List<Boolean> parseBoolList(@Nullable ConfigNode node) {
        if (!(node instanceof ConfigNode.ListNode list)) {
            return List.of();
        }
        List<Boolean> out = new ArrayList<>(list.elements().size());
        for (ConfigNode el : list.elements()) {
            Object raw = el.rawValue();
            if (raw instanceof Boolean b) {
                out.add(b);
            } else if (raw != null) {
                out.add(Boolean.parseBoolean(String.valueOf(raw).trim()));
            }
        }
        return List.copyOf(out);
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
