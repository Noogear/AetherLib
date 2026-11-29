package com.aether.gui.trmenu;

import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.gui.config.GuiItemSpec;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parses TrMenu-style YAML menu files ({@code Title}, {@code Layout}, {@code Icons}, {@code Options})
 * from an {@code aether-config} {@link ConfigSection}.
 *
 * <p>Accepts both standard YAML layout rows ({@code "#########"}) and TrMenu backtick-quoted rows
 * ({@code "`#########`"}), case-insensitive top-level keys, nested {@code display:} or flat item
 * fields, conditional sub-icons ({@code icons:}), and per-click-type {@code actions:}.
 */
public final class TrMenuParser {

    private TrMenuParser() {
    }

    public static TrMenuSpec parse(String id, ConfigSection root) {
        // Title: single string or list of animated titles
        List<String> titles = parseTitles(root);

        // Options
        int titleUpdateTicks = 0;
        long minClickDelayMs = 100L;
        boolean backOnClose = false;
        boolean sharedPane = true;
        ConfigSection opts = firstSection(root, "Options", "options");
        if (opts != null) {
            titleUpdateTicks = firstInt(opts, 0, "Title-Update", "title-update", "titleUpdate");
            minClickDelayMs = firstLong(opts, 100L, "Min-Click-Delay", "min-click-delay", "minClickDelay");
            backOnClose = firstBoolean(opts, false, "Back-On-Close", "back-on-close", "backOnClose");
            sharedPane = firstBoolean(opts, true, "Shared-Pane", "shared-pane", "sharedPane");
        }

        // Layout: strips optional TrMenu backticks `...`
        List<String> rawLayout = firstStringList(root, "Layout", "layout", "rows");
        List<String> layout = new ArrayList<>(rawLayout.size());
        for (String row : rawLayout) {
            if (row != null) {
                layout.add(stripBackticks(row));
            }
        }

        // Icons
        Map<Character, TrIconSpec> icons = new LinkedHashMap<>();
        ConfigSection iconsSec = firstSection(root, "Icons", "icons");
        if (iconsSec != null) {
            for (String key : iconsSec.keys()) {
                if (key.isEmpty()) continue;
                char symbol = key.charAt(0);
                icons.put(symbol, parseIcon(symbol, iconsSec.section(key)));
            }
        }

        return new TrMenuSpec(id, titles, titleUpdateTicks, minClickDelayMs, backOnClose, sharedPane, layout, icons);
    }

    private static TrIconSpec parseIcon(char symbol, ConfigSection sec) {
        String condition = blankToNull(firstString(sec, null, "condition", "Condition", "requirement"));
        int updateTicks = firstInt(sec, 0, "update", "update-ticks", "updateTicks");
        boolean refreshOnClick = firstBoolean(sec, false, "refresh-on-click", "update-on-click", "refreshOnClick");
        long throttleMs = hasAny(sec, "throttle", "click-throttle-ms", "throttle-ms")
                ? firstLong(sec, -1L, "throttle", "click-throttle-ms", "throttle-ms")
                : -1L;

        ConfigSection displaySec = firstSection(sec, "display", "Display", "item");
        GuiItemSpec display = displaySec != null
                ? parseDisplay(displaySec)
                : (hasAny(sec, "material", "mat") ? parseDisplay(sec) : null);

        // Conditional priority sub-icons (icons: list of maps)
        List<TrIconSpec> subIcons = new ArrayList<>();
        ConfigNode rawSub = firstNode(sec, "icons", "Icons", "variants");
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

        // Actions map: all, left, right, shift_left, shift_right, middle, drop, offhand
        Map<String, List<String>> actions = parseActions(sec);

        return new TrIconSpec(symbol, condition, display, updateTicks, refreshOnClick, throttleMs, subIcons, actions);
    }

    private static GuiItemSpec parseDisplay(ConfigSection sec) {
        String material = blankToNull(firstString(sec, null, "material", "mat"));
        int amount = firstInt(sec, 1, "amount", "count");
        String name = hasAny(sec, "name", "display-name")
                ? firstString(sec, null, "name", "display-name")
                : null;
        List<String> lore = firstStringList(sec, "lore");
        boolean glow = firstBoolean(sec, false, "glow", "shiny");
        boolean hideTooltip = firstBoolean(sec, false, "hide-tooltip", "hideTooltip");
        String itemModel = blankToNull(firstString(sec, null, "item-model", "itemModel"));
        Integer cmd = null;
        if (hasAny(sec, "custom-model-data", "customModelData", "model-data")) {
            cmd = firstInt(sec, 0, "custom-model-data", "customModelData", "model-data");
        }
        String head = blankToNull(firstString(sec, null, "head", "skull", "texture"));
        String color = blankToNull(firstString(sec, null, "color", "dye"));
        List<String> flags = firstStringList(sec, "flags", "item-flags", "itemFlags");
        String clickSound = blankToNull(firstString(sec, null, "click-sound", "sound"));

        return new GuiItemSpec(material, amount, name, lore, glow, hideTooltip, itemModel, cmd, head, color, flags, clickSound);
    }

    private static Map<String, List<String>> parseActions(ConfigSection sec) {
        ConfigNode raw = firstNode(sec, "actions", "Actions");
        if (raw == null) {
            return Map.of();
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (raw instanceof ConfigNode.ScalarNode scalar) {
            String s = (scalar.value() != null ? String.valueOf(scalar.value()) : null);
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
                    String s = (scalar.value() != null ? String.valueOf(scalar.value()) : null);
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
        ConfigNode node = firstNode(root, "Title", "title");
        if (node instanceof ConfigNode.ListNode listNode) {
            List<String> titles = extractStrings(listNode);
            if (!titles.isEmpty()) return titles;
        } else if (node instanceof ConfigNode.ScalarNode scalar && (scalar.value() != null ? String.valueOf(scalar.value()) : null) != null) {
            return List.of((scalar.value() != null ? String.valueOf(scalar.value()) : null));
        }
        return List.of("");
    }

    private static List<String> extractStrings(ConfigNode.ListNode listNode) {
        List<String> out = new ArrayList<>(listNode.elements().size());
        for (ConfigNode elem : listNode.elements()) {
            if (elem instanceof ConfigNode.ScalarNode scalar && (scalar.value() != null ? String.valueOf(scalar.value()) : null) != null) {
                out.add((scalar.value() != null ? String.valueOf(scalar.value()) : null));
            }
        }
        return out;
    }

    private static String stripBackticks(String row) {
        String s = row;
        if (s.length() >= 2 && s.charAt(0) == '`' && s.charAt(s.length() - 1) == '`') {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static @Nullable ConfigNode firstNode(ConfigSection sec, String... keys) {
        for (String key : keys) {
            if (sec.has(key)) {
                var entry = sec.node().entries().get(key); return entry != null ? entry.value() : null;
            }
        }
        return null;
    }

    private static @Nullable ConfigSection firstSection(ConfigSection sec, String... keys) {
        for (String key : keys) {
            if (sec.has(key)) {
                return sec.section(key);
            }
        }
        return null;
    }

    private static boolean hasAny(ConfigSection sec, String... keys) {
        for (String key : keys) {
            if (sec.has(key)) return true;
        }
        return false;
    }

    private static @Nullable String firstString(ConfigSection sec, @Nullable String def, String... keys) {
        for (String key : keys) {
            if (sec.has(key)) {
                return sec.getString(key, def);
            }
        }
        return def;
    }

    private static int firstInt(ConfigSection sec, int def, String... keys) {
        for (String key : keys) {
            if (sec.has(key)) {
                return sec.getInt(key, def);
            }
        }
        return def;
    }

    private static long firstLong(ConfigSection sec, long def, String... keys) {
        for (String key : keys) {
            if (sec.has(key)) {
                return sec.getLong(key, def);
            }
        }
        return def;
    }

    private static boolean firstBoolean(ConfigSection sec, boolean def, String... keys) {
        for (String key : keys) {
            if (sec.has(key)) {
                return sec.getBoolean(key, def);
            }
        }
        return def;
    }

    private static List<String> firstStringList(ConfigSection sec, String... keys) {
        for (String key : keys) {
            if (sec.has(key)) {
                return sec.getStringList(key);
            }
        }
        return List.of();
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
