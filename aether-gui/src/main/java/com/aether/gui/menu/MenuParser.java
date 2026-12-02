package com.aether.gui.menu;

import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.gui.item.GuiItemSpec;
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

    private MenuParser() {
    }

    public static MenuSpec parse(String id, ConfigSection root) {
        List<String> titles = parseTitles(root);
        int titleUpdateTicks = root.has("title-update") ? root.getInt("title-update", 0) : 0;

        long minClickDelayMs = 100L;
        boolean backOnClose = false;
        boolean sharedPane = true;
        if (root.has("options")) {
            ConfigSection opts = root.section("options");
            minClickDelayMs = opts.getLong("min-click-delay", 100L);
            backOnClose = opts.getBoolean("back-on-close", false);
            sharedPane = opts.getBoolean("shared-pane", true);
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
                icons.put(symbol, parseIcon(symbol, iconsSec.section(key)));
            }
        }

        Map<String, Object> extra = parseExtra(root);

        return new MenuSpec(
                id, titles, titleUpdateTicks, minClickDelayMs, backOnClose, sharedPane,
                openActions, closeActions, layout, icons, extra
        );
    }

    private static MenuIconSpec parseIcon(char symbol, ConfigSection sec) {
        String condition = blankToNull(sec.getString("condition", null));
        int updateTicks = sec.getInt("update", 0);
        boolean refreshOnClick = sec.getBoolean("refresh", false);
        long throttleMs = sec.has("throttle") ? sec.getLong("throttle", -1L) : -1L;

        GuiItemSpec display = sec.has("display") ? parseDisplay(sec.section("display")) : null;

        List<MenuIconSpec> subIcons = new ArrayList<>();
        ConfigNode rawSub = nodeOf(sec, "icons");
        if (rawSub instanceof ConfigNode.ListNode listNode) {
            for (ConfigNode elem : listNode.elements()) {
                if (elem instanceof ConfigNode.MapNode mapNode) {
                    ConfigSection subSec = ConfigSection.ofNode(
                            sec.source(), sec.basePath() + ".icons", mapNode, sec.diagnostics(), sec.codecs()
                    );
                    subIcons.add(parseIcon(symbol, subSec));
                }
            }
        }

        Map<String, List<String>> actions = parseActions(sec);
        String permission = blankToNull(sec.getString("permission", null));
        Set<String> visibleJobs = new LinkedHashSet<>();
        for (String job : sec.getStringList("visible-jobs")) {
            if (job != null && !job.isBlank()) {
                visibleJobs.add(job.trim().toLowerCase(Locale.ROOT));
            }
        }
        return new MenuIconSpec(symbol, condition, display, updateTicks, refreshOnClick, throttleMs, subIcons, actions, permission, visibleJobs);
    }

    public static GuiItemSpec parseDisplay(ConfigSection sec) {
        String material = blankToNull(sec.getString("material", null));
        int amount = sec.getInt("amount", 1);
        String name = sec.has("name") ? sec.getString("name", null) : null;
        List<String> lore = sec.has("lore") ? sec.getStringList("lore") : List.of();
        boolean glow = sec.getBoolean("glow", false);
        boolean hideTooltip = sec.getBoolean("hide-tooltip", false);
        String itemModel = blankToNull(sec.getString("item-model", null));
        Integer cmd = sec.has("custom-model-data") ? sec.getInt("custom-model-data", 0) : null;
        String head = null;
        if (material != null && material.toLowerCase(Locale.ROOT).startsWith("head:")) {
            head = blankToNull(material.substring("head:".length()));
            material = "PLAYER_HEAD";
        }
        String color = blankToNull(sec.getString("color", null));
        List<String> flags = sec.has("flags") ? sec.getStringList("flags") : List.of();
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

        return new GuiItemSpec(material, amount, name, lore, glow, hideTooltip, itemModel, cmd, head, color, flags, clickSound, enchantments, trimMaterial, trimPattern);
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
