package com.aether.gui.menu;

import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.item.GuiItemSpec;
import com.aether.item.ItemCodecs;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Strict Aether declarative YAML menu parser ({@code title}, {@code title-update}, {@code options},
 * {@code events}, {@code layout}, {@code icons}) with zero legacy alias bloat.
 */
public final class MenuParser {

    public record MenuDefaults(
            long minClickDelayMs,
            boolean backOnClose,
            boolean sharedPane,
            MenuSpec.MenuType type
    ) {
        public static final MenuDefaults DEFAULT = new MenuDefaults(100L, false, true, MenuSpec.MenuType.CHEST);

        public MenuDefaults {
            minClickDelayMs = Math.max(0L, minClickDelayMs);
            type = type != null ? type : MenuSpec.MenuType.CHEST;
        }
    }

    private MenuParser() {
    }

    public static MenuSpec parse(String id, ConfigSection root) {
        return parse(id, root, MenuDefaults.DEFAULT);
    }

    public static MenuSpec parse(String id, ConfigSection root, @Nullable MenuDefaults defaults) {
        MenuDefaults def = defaults != null ? defaults : MenuDefaults.DEFAULT;
        List<String> titles = parseTitles(root);
        int titleUpdateTicks = root.has("title-update") ? root.getInt("title-update", 0) : 0;

        long minClickDelayMs = def.minClickDelayMs();
        boolean backOnClose = def.backOnClose();
        boolean sharedPane = def.sharedPane();
        MenuSpec.MenuType type = MenuSpec.MenuType.parse(root.getString("type", null), def.type());
        if (root.has("options")) {
            ConfigSection opts = root.section("options");
            minClickDelayMs = opts.getLong("min-click-delay", def.minClickDelayMs());
            backOnClose = opts.getBoolean("back-on-close", def.backOnClose());
            sharedPane = opts.getBoolean("shared-pane", def.sharedPane());
            if (opts.has("type")) {
                type = MenuSpec.MenuType.parse(opts.getString("type", null), type);
            }
        }

        List<String> openActions = List.of();
        List<String> closeActions = List.of();
        if (root.has("events")) {
            ConfigSection events = root.section("events");
            openActions = events.has("open") ? events.getStringList("open") : List.of();
            closeActions = events.has("close") ? events.getStringList("close") : List.of();
        }

        List<String> rawLayout = root.has("layout") ? root.getStringList("layout") : List.of();
        List<String> layout = new ArrayList<>(rawLayout.size());
        for (String row : rawLayout) {
            if (row != null) {
                layout.add(stripBackticks(row));
            }
        }

        Map<Character, MenuIconSpec> icons = new LinkedHashMap<>();
        if (root.has("icons")) {
            ConfigSection iconsSec = root.section("icons");
            for (String key : iconsSec.keys()) {
                if (key.isEmpty()) continue;
                char symbol = key.charAt(0);
                icons.put(symbol, parseIcon(symbol, iconsSec.section(key), null, null));
            }
        }

        Map<String, Object> extra = parseExtra(root);

        return new MenuSpec(
                id, titles, titleUpdateTicks, minClickDelayMs, backOnClose, sharedPane,
                openActions, closeActions, layout, icons, extra, type
        );
    }

    private static MenuIconSpec parseIcon(
            char symbol,
            ConfigSection sec,
            @Nullable GuiItemSpec parentDisplay,
            @Nullable Map<String, List<String>> parentActions
    ) {
        String condition = blankToNull(sec.getString("condition", null));
        int updateTicks = sec.getInt("update", 0);
        boolean refreshOnClick = sec.getBoolean("refresh", false);
        long throttleMs = sec.has("throttle") ? sec.getLong("throttle", -1L) : -1L;

        GuiItemSpec display;
        if (sec.has("display")) {
            ConfigSection dispSec = sec.section("display");
            GuiItemSpec parsed = parseDisplay(dispSec);
            boolean inheritDisplay = parentDisplay != null && !parentDisplay.hideTooltip() && !parsed.hideTooltip();
            display = inheritDisplay ? mergeDisplay(parentDisplay, dispSec, parsed) : parsed;
        } else {
            display = parentDisplay;
        }

        Map<String, List<String>> actions;
        if (sec.has("actions")) {
            actions = parseActions(sec);
        } else if (parentActions != null && !parentActions.isEmpty() && (display == null || !display.hideTooltip())) {
            actions = parentActions;
        } else {
            actions = Map.of();
        }

        List<MenuIconSpec> subIcons = new ArrayList<>();
        ConfigNode rawSub = nodeOf(sec, "icons");
        if (rawSub instanceof ConfigNode.ListNode listNode) {
            for (ConfigNode elem : listNode.elements()) {
                if (elem instanceof ConfigNode.MapNode mapNode) {
                    ConfigSection subSec = ConfigSection.ofNode(
                            sec.source(), sec.basePath() + ".icons", mapNode, sec.diagnostics(), sec.codecs()
                    );
                    subIcons.add(parseIcon(symbol, subSec, display, actions));
                }
            }
        }

        String permission = blankToNull(sec.getString("permission", null));
        String source = blankToNull(sec.getString("source", null));
        String emptyIconRaw = blankToNull(sec.getString("empty-icon", null));
        Character emptyIcon = (emptyIconRaw != null && !emptyIconRaw.isEmpty()) ? emptyIconRaw.charAt(0) : null;
        String loreMode = blankToNull(sec.getString("lore-mode", null));
        boolean appendLore = "append".equalsIgnoreCase(loreMode);
        String slotType = blankToNull(sec.getString("slot-type", null));
        String inventoryId = blankToNull(sec.getString("inventory", null));
        String visibleIf = blankToNull(sec.getString("visible-if", null));
        String extensionRef = blankToNull(sec.getString("extension", null));
        return new MenuIconSpec(
                symbol, condition, display, updateTicks, refreshOnClick, throttleMs,
                subIcons, actions, permission, source, emptyIcon, appendLore, slotType, inventoryId,
                visibleIf, extensionRef
        );
    }

    private static GuiItemSpec mergeDisplay(GuiItemSpec parent, ConfigSection subSec, GuiItemSpec sub) {
        boolean hasExplicitMaterial = subSec.has("material");
        boolean hasExplicitHead = subSec.has("head") || subSec.has("skull") || subSec.has("skin");
        String material = (hasExplicitMaterial || hasExplicitHead) ? sub.material() : parent.material();
        int amount = subSec.has("amount") ? sub.amount() : parent.amount();
        String name = subSec.has("name") ? sub.name() : parent.name();
        List<String> lore = subSec.has("lore") ? sub.lore() : parent.lore();
        boolean glow = subSec.has("glow") ? sub.glow() : parent.glow();
        boolean hideTooltip = subSec.has("hide-tooltip") ? sub.hideTooltip() : parent.hideTooltip();
        String itemModel = subSec.has("item-model") ? sub.itemModel() : parent.itemModel();
        Integer cmd = subSec.has("custom-model-data") ? sub.customModelData() : parent.customModelData();
        String head;
        if (hasExplicitHead || (hasExplicitMaterial && sub.head() != null)) {
            head = sub.head();
        } else if (hasExplicitMaterial && !"PLAYER_HEAD".equalsIgnoreCase(sub.material())) {
            head = null;
        } else {
            head = parent.head();
        }
        String color = subSec.has("color") ? sub.color() : parent.color();
        List<String> flags = (subSec.has("flags") || subSec.has("item-flags")) ? sub.itemFlags() : parent.itemFlags();
        String clickSound = subSec.has("click-sound") ? sub.clickSound() : parent.clickSound();
        Map<String, Integer> enchantments = subSec.has("enchantments") ? sub.enchantments() : parent.enchantments();
        String trimMaterial = (subSec.has("trim-material") || subSec.has("trim")) ? sub.trimMaterial() : parent.trimMaterial();
        String trimPattern = (subSec.has("trim-pattern") || subSec.has("trim")) ? sub.trimPattern() : parent.trimPattern();
        Boolean glintOverride = subSec.has("glint-override") ? sub.glintOverride() : parent.glintOverride();
        String tooltipStyle = subSec.has("tooltip-style") ? sub.tooltipStyle() : parent.tooltipStyle();
        String rarity = subSec.has("rarity") ? sub.rarity() : parent.rarity();
        boolean unbreakable = subSec.has("unbreakable") ? sub.unbreakable() : parent.unbreakable();
        Integer maxStackSize = subSec.has("max-stack-size") ? sub.maxStackSize() : parent.maxStackSize();
        Integer damage = subSec.has("damage") ? sub.damage() : parent.damage();
        String potionType = subSec.has("potion-type") ? sub.potionType() : parent.potionType();
        boolean hasCmd = subSec.has("custom-model-data");
        List<Float> cmdFloats = hasCmd ? sub.customModelFloats() : parent.customModelFloats();
        List<Boolean> cmdFlags = hasCmd ? sub.customModelFlags() : parent.customModelFlags();
        List<String> cmdStrings = hasCmd ? sub.customModelStrings() : parent.customModelStrings();
        List<String> cmdColors = hasCmd ? sub.customModelColors() : parent.customModelColors();
        List<String> bannerPatterns = subSec.has("banner-patterns") ? sub.bannerPatterns() : parent.bannerPatterns();
        return new GuiItemSpec(
                material, amount, name, lore, glow, hideTooltip,
                itemModel, cmd, head, color, flags, clickSound,
                enchantments, trimMaterial, trimPattern,
                glintOverride, tooltipStyle, rarity, unbreakable,
                maxStackSize, damage, potionType,
                cmdFloats, cmdFlags, cmdStrings, cmdColors, bannerPatterns
        );
    }

    public static GuiItemSpec parseDisplay(ConfigSection sec) {
        return ItemCodecs.parseGuiItemSpec(sec);
    }

    private static Map<String, List<String>> parseActions(ConfigSection sec) {
        ConfigNode raw = nodeOf(sec, "actions");
        if (raw == null) {
            return Map.of();
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (raw instanceof ConfigNode.ScalarNode scalar) {
            String s = scalarToString(scalar);
            if (s != null && !s.isBlank()) {
                result.put("all", List.of(s.trim()));
            }
            return result;
        }
        if (raw instanceof ConfigNode.ListNode listNode) {
            List<String> list = extractStrings(listNode);
            if (!list.isEmpty()) {
                result.put("all", list);
            }
            return result;
        }
        if (raw instanceof ConfigNode.MapNode mapNode) {
            for (ConfigNode.MapEntry entry : mapNode.entries().values()) {
                String clickKey = entry.key().trim().toLowerCase(Locale.ROOT);
                ConfigNode val = entry.value();
                if (val instanceof ConfigNode.ScalarNode scalar) {
                    String s = scalarToString(scalar);
                    if (s != null && !s.isBlank()) {
                        result.put(clickKey, List.of(s.trim()));
                    }
                } else if (val instanceof ConfigNode.ListNode listNode) {
                    List<String> list = extractStrings(listNode);
                    if (!list.isEmpty()) {
                        result.put(clickKey, list);
                    }
                }
            }
        }
        return result;
    }

    private static List<String> parseTitles(ConfigSection root) {
        ConfigNode node = nodeOf(root, "title");
        if (node instanceof ConfigNode.ListNode listNode) {
            List<String> titles = extractStrings(listNode);
            if (!titles.isEmpty()) return titles;
        } else if (node instanceof ConfigNode.ScalarNode scalar) {
            String s = scalarToString(scalar);
            if (s != null) return List.of(s);
        }
        return List.of("");
    }

    private static List<String> extractStrings(ConfigNode.ListNode listNode) {
        List<String> out = new ArrayList<>(listNode.elements().size());
        for (ConfigNode elem : listNode.elements()) {
            if (elem instanceof ConfigNode.ScalarNode scalar) {
                String s = scalarToString(scalar);
                if (s != null) out.add(s);
            }
        }
        return out;
    }

    private static @Nullable String scalarToString(ConfigNode.ScalarNode scalar) {
        return scalar.value() != null ? String.valueOf(scalar.value()) : null;
    }

    private static String stripBackticks(String row) {
        if (row.length() >= 2 && row.charAt(0) == '`' && row.charAt(row.length() - 1) == '`') {
            return row.substring(1, row.length() - 1);
        }
        return row;
    }

    private static @Nullable ConfigNode nodeOf(ConfigSection sec, String key) {
        if (!sec.has(key)) return null;
        var entry = sec.node().entries().get(key);
        return entry != null ? entry.value() : null;
    }

    private static Map<String, Object> parseExtra(ConfigSection root) {
        ConfigNode raw = nodeOf(root, "extra");
        if (!(raw instanceof ConfigNode.MapNode mapNode)) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (ConfigNode.MapEntry entry : mapNode.entries().values()) {
            Object converted = convertExtraNode(entry.value());
            if (converted != null) {
                out.put(entry.key(), converted);
            }
        }
        return out;
    }

    private static @Nullable Object convertExtraNode(@Nullable ConfigNode node) {
        if (node instanceof ConfigNode.ScalarNode scalar) {
            return scalar.value();
        }
        if (node instanceof ConfigNode.ListNode listNode) {
            List<Object> items = new ArrayList<>(listNode.elements().size());
            for (ConfigNode elem : listNode.elements()) {
                Object val = convertExtraNode(elem);
                if (val != null) {
                    items.add(val);
                }
            }
            return List.copyOf(items);
        }
        if (node instanceof ConfigNode.MapNode mapNode) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (ConfigNode.MapEntry entry : mapNode.entries().values()) {
                Object val = convertExtraNode(entry.value());
                if (val != null) {
                    map.put(entry.key(), val);
                }
            }
            return java.util.Collections.unmodifiableMap(map);
        }
        return null;
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
