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
import java.util.Map;

/**
 * Strict Aether declarative YAML menu parser ({@code title}, {@code title-update}, {@code options},
 * {@code events}, {@code layout}, {@code icons}) with zero legacy alias bloat.
 */
public final class MenuParser {

    public record MenuDefaults(
            long minClickDelayMs,
            boolean backOnClose,
            MenuSpec.MenuType type
    ) {
        public static final MenuDefaults DEFAULT = new MenuDefaults(100L, false, MenuSpec.MenuType.CHEST);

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
        String defaultLayout = null;
        MenuSpec.MenuType type = MenuSpec.MenuType.parse(root.getString("type", null), def.type());
        if (root.has("options")) {
            ConfigSection opts = root.section("options");
            minClickDelayMs = opts.getLong("min-click-delay", def.minClickDelayMs());
            backOnClose = opts.getBoolean("back-on-close", def.backOnClose());
            defaultLayout = blankToNull(opts.getString("default-layout", null));
            if (opts.has("type")) {
                type = MenuSpec.MenuType.parse(opts.getString("type", null), type);
            }
        }

        List<MenuReactionSpec> openActions = List.of();
        List<MenuReactionSpec> closeActions = List.of();
        if (root.has("events")) {
            ConfigSection events = root.section("events");
            openActions = parseReactions(events, nodeOf(events, "open"));
            closeActions = parseReactions(events, nodeOf(events, "close"));
        }

        Map<String, List<String>> layouts = parseLayouts(root);
        List<String> primaryLayout = layouts.isEmpty() ? List.of() : layouts.values().iterator().next();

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
        MenuSpec.RenderType renderType = MenuSpec.RenderType.valueOf(
                root.getString("render-type", "window").trim().toUpperCase(Locale.ROOT));
        MenuSpec.DialogSpec dialog = renderType == MenuSpec.RenderType.DIALOG ? parseDialog(root.section("dialog")) : null;

        return new MenuSpec(
                id, titles, titleUpdateTicks, minClickDelayMs, backOnClose,
                openActions, closeActions, primaryLayout, icons, extra, type, layouts, defaultLayout, renderType, dialog
        );
    }

    /**
     * Parses {@code layout:} supporting all 3 forms seamlessly:
     * <ol>
     *   <li>Single layout: {@code layout: ['#########', ...]}</li>
     *   <li>Indexed multi-layout: {@code layout: [['#########', ...], ['#########', ...]]}</li>
     *   <li>Named multi-layout: {@code layout: { overview: [...], ledger: [...] }}</li>
     * </ol>
     */
    private static Map<String, List<String>> parseLayouts(ConfigSection root) {
        ConfigNode raw = nodeOf(root, "layout");
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (raw instanceof ConfigNode.MapNode mapNode) {
            for (ConfigNode.MapEntry entry : mapNode.entries().values()) {
                if (entry.value() instanceof ConfigNode.ListNode rowsNode) {
                    result.put(entry.key().trim().toLowerCase(Locale.ROOT), extractLayoutRows(rowsNode));
                }
            }
            return result;
        }
        if (raw instanceof ConfigNode.ListNode listNode) {
            if (listNode.elements().isEmpty()) {
                return result;
            }
            boolean nestedMulti = listNode.elements().getFirst() instanceof ConfigNode.ListNode;
            if (nestedMulti) {
                int idx = 0;
                for (ConfigNode elem : listNode.elements()) {
                    if (elem instanceof ConfigNode.ListNode rowsNode) {
                        result.put(String.valueOf(idx++), extractLayoutRows(rowsNode));
                    }
                }
            } else {
                result.put("0", extractLayoutRows(listNode));
            }
        }
        return result;
    }

    private static List<String> extractLayoutRows(ConfigNode.ListNode rowsNode) {
        List<String> rows = new ArrayList<>(rowsNode.elements().size());
        for (ConfigNode elem : rowsNode.elements()) {
            if (elem instanceof ConfigNode.ScalarNode scalar) {
                String s = scalarToString(scalar);
                if (s != null) {
                    rows.add(stripBackticks(s));
                }
            }
        }
        return rows;
    }

    private static MenuIconSpec parseIcon(
            char symbol,
            ConfigSection sec,
            @Nullable GuiItemSpec parentDisplay,
            @Nullable Map<String, List<MenuReactionSpec>> parentActions
    ) {
        if (sec.has("confirm")) {
            throw new IllegalArgumentException("Legacy confirm block at " + sec.basePath()
                    + ". Use slot state or open a confirmation menu before executing the action.");
        }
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

        Map<String, List<MenuReactionSpec>> actions;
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
                itemModel, head, color, flags, clickSound,
                enchantments, trimMaterial, trimPattern,
                glintOverride, tooltipStyle, rarity, unbreakable,
                maxStackSize, damage, potionType,
                cmdFloats, cmdFlags, cmdStrings, cmdColors, bannerPatterns
        );
    }

    public static GuiItemSpec parseDisplay(ConfigSection sec) {
        return ItemCodecs.parseGuiItemSpec(sec);
    }

    private static MenuSpec.DialogSpec parseDialog(ConfigSection section) {
        String type = section.getString("type", "confirmation");
        String yes = section.getString("yes-icon", "Y");
        String no = section.getString("no-icon", "N");
        if (!"confirmation".equalsIgnoreCase(type) || yes.length() != 1 || no.length() != 1 || yes.equals(no)) {
            throw new IllegalArgumentException("Invalid confirmation dialog at " + section.basePath());
        }
        return new MenuSpec.DialogSpec(section.getString("body", ""), yes.charAt(0), no.charAt(0),
                blankToNull(section.getString("destructive-if", null)));
    }

    private static Map<String, List<MenuReactionSpec>> parseActions(ConfigSection sec) {
        ConfigNode raw = nodeOf(sec, "actions");
        if (raw instanceof ConfigNode.MapNode map && !map.entries().containsKey("condition")) {
            Map<String, List<MenuReactionSpec>> result = new LinkedHashMap<>();
            for (ConfigNode.MapEntry entry : map.entries().values()) {
                result.put(entry.key().trim().toLowerCase(Locale.ROOT), parseReactions(sec, entry.value()));
            }
            return result;
        }
        List<MenuReactionSpec> reactions = parseReactions(sec, raw);
        return reactions.isEmpty() ? Map.of() : Map.of("all", reactions);
    }

    private static List<MenuReactionSpec> parseReactions(ConfigSection sec, @Nullable ConfigNode raw) {
        if (raw == null) return List.of();
        if (raw instanceof ConfigNode.ListNode list) {
            List<MenuReactionSpec> reactions = new ArrayList<>();
            for (ConfigNode element : list.elements()) {
                reactions.addAll(parseReactions(sec, element));
            }
            return List.copyOf(reactions);
        }
        if (raw instanceof ConfigNode.ScalarNode scalar) {
            String line = scalarToString(scalar);
            return line == null || line.isBlank() ? List.of() : List.of(new MenuReactionSpec.ActionLine(line.trim()));
        }
        if (raw instanceof ConfigNode.MapNode map) {
            ConfigSection branch = ConfigSection.ofNode(sec.source(), sec.basePath(), map, sec.diagnostics(), sec.codecs());
            String condition = blankToNull(branch.getString("condition", null));
            if (condition != null && branch.keys().stream().allMatch(
                    key -> key.equals("condition") || key.equals("actions") || key.equals("deny"))) {
                return List.of(new MenuReactionSpec.Conditional(condition,
                        parseReactions(branch, nodeOf(branch, "actions")), parseReactions(branch, nodeOf(branch, "deny"))));
            }
        }
        throw new IllegalArgumentException("Invalid menu reaction at " + sec.basePath());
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
