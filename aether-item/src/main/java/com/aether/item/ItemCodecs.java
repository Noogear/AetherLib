package com.aether.item;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.node.ConfigDocument;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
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
                    String trimmed = raw != null ? raw.trim() : "";
                    if (trimmed.toLowerCase(Locale.ROOT).startsWith("head:")) {
                        String head = blankToNull(trimmed.substring("head:".length()));
                        return new GuiItemSpec(
                                "PLAYER_HEAD", 1, null, List.of(), false, false,
                                null, head, null, List.of(), null,
                                Map.of(), null, null, null, null, null, false, null, null, null,
                                List.of(), List.of(), List.of(), List.of(), List.of()
                        );
                    }
                    if (trimmed.toLowerCase(Locale.ROOT).startsWith("model:")) {
                        String model = blankToNull(trimmed.substring("model:".length()));
                        return new GuiItemSpec(
                                "PAPER", 1, null, List.of(), false, false,
                                model, null, null, List.of(), null,
                                Map.of(), null, null, null, null, null, false, null, null, null,
                                List.of(), List.of(), List.of(), List.of(), List.of()
                        );
                    }
                    int hashIdx = trimmed.indexOf('#');
                    if (hashIdx > 0 && hashIdx < trimmed.length() - 1) {
                        String mat = trimmed.substring(0, hashIdx).trim();
                        String model = blankToNull(trimmed.substring(hashIdx + 1));
                        return new GuiItemSpec(
                                mat.isBlank() ? "PAPER" : mat, 1, null, List.of(), false, false,
                                model, null, null, List.of(), null,
                                Map.of(), null, null, null, null, null, false, null, null, null,
                                List.of(), List.of(), List.of(), List.of(), List.of()
                        );
                    }
                    return GuiItemSpec.simple(!trimmed.isBlank() ? trimmed : "STONE");
                }
                return parseGuiItemSpec(val.asSection());
            },
            (spec, ctx) -> encodeGuiItemSpec(spec)
    );

    public static final ConfigCodec<LocalItemPriceTable> ITEM_PRICE_TABLE = ConfigCodec.of(value -> {
        ConfigSection section = value.asSection();
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        for (String key : section.keys()) {
            var price = section.valueExact(key);
            try {
                prices.put(key, new BigDecimal(price.asString("")));
            } catch (NumberFormatException ex) {
                price.diagnostics().warn(com.aether.config.diagnostic.DiagnosticCategory.TYPE,
                        price.node().span(), section.fullPath(key), "Expected a decimal item price");
            }
        }
        return LocalItemPriceTable.compile(prices, section.diagnostics(), section.source());
    }, (table, context) -> ConfigDocument.toNode(table.rawPrices()));

    public static final ConfigCodec<CompiledItemMatcher> COMPILED_ITEM_MATCHER = ConfigCodec.of(
            value -> CompiledItemMatcher.compile(value.node() instanceof ConfigNode.ScalarNode
                    ? List.of(value.asString("")) : value.asStringList()),
            (matcher, context) -> ConfigDocument.toNode(matcher.specs()));

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        return registry.register(GuiItemSpec.class, GUI_ITEM_SPEC)
                .register(LocalItemPriceTable.class, ITEM_PRICE_TABLE)
                .register(CompiledItemMatcher.class, COMPILED_ITEM_MATCHER);
    }

    public static GuiItemSpec parseGuiItemSpec(ConfigSection sec) {
        return parseGuiItemSpec(sec, blankToNull(sec.getString("material", null)), null, List.of());
    }

    public static GuiItemSpec parseGuiItemSpec(ConfigSection sec, @Nullable String material,
                                               @Nullable String defaultName, List<String> defaultLore) {
        int amount = sec.getInt("amount", 1);
        String name = sec.getString("name", defaultName);
        List<String> lore = sec.has("lore") ? sec.getStringList("lore") : defaultLore;
        boolean glow = sec.getBoolean("glow", false);
        boolean hideTooltip = sec.getBoolean("hide-tooltip", false);
        String itemModel = blankToNull(sec.getString("item-model", null));
        List<Float> cmdFloats = List.of();
        List<Boolean> cmdFlags = List.of();
        List<String> cmdStrings = List.of();
        List<String> cmdColors = List.of();
        if (sec.has("custom-model-data")) {
            if (!(sec.node().child("custom-model-data") instanceof ConfigNode.MapNode)) {
                throw new IllegalArgumentException("custom-model-data requires a map with floats, flags, strings or colors");
            }
            ConfigSection cmdSec = sec.section("custom-model-data");
            cmdSec.warnUnknownKeys(Set.of("floats", "flags", "strings", "colors"));
            cmdFloats = parseFloatList(cmdSec.node().child("floats"));
            cmdFlags = parseBoolList(cmdSec.node().child("flags"));
            cmdStrings = cmdSec.getStringList("strings");
            cmdColors = cmdSec.getStringList("colors");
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
                itemModel, head, color, flags, clickSound,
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
