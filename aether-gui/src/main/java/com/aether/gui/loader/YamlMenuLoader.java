package com.aether.gui.loader;

import com.aether.config.view.ConfigSection;
import com.aether.gui.config.GuiButtonSpec;
import com.aether.gui.config.GuiItemSpec;
import com.aether.gui.config.GuiLayoutConfig;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Parses declarative YAML menu blueprints from {@code aether-config} {@link ConfigSection}
 * into {@link GuiLayoutConfig}.
 */
public final class YamlMenuLoader {

    private YamlMenuLoader() {
    }

    public static GuiLayoutConfig parse(String id, ConfigSection root) {
        String title = root.getString("title", id);
        List<String> layout = root.has("layout")
                ? root.getStringList("layout")
                : root.getStringList("rows");

        Map<String, GuiItemSpec> items = new LinkedHashMap<>();
        if (root.has("items")) {
            ConfigSection itemsSec = root.section("items");
            for (String key : itemsSec.keys()) {
                items.put(key, parseItem(itemsSec.section(key)));
            }
        }

        Map<Character, GuiButtonSpec> buttons = new LinkedHashMap<>();
        if (root.has("buttons")) {
            ConfigSection buttonsSec = root.section("buttons");
            for (String key : buttonsSec.keys()) {
                if (key.isEmpty()) {
                    continue;
                }
                char symbol = key.charAt(0);
                ConfigSection btnSec = buttonsSec.section(key);
                String action = btnSec.getString("action", "");
                String permission = blankToNull(btnSec.getString("permission", null));
                String clickSound = blankToNull(btnSec.getString("click-sound", btnSec.getString("clickSound", null)));
                long clickThrottleMs = btnSec.has("click-throttle-ms")
                        ? btnSec.getLong("click-throttle-ms", 0L)
                        : btnSec.getLong("throttle-ms", 0L);
                int updateTicks = btnSec.has("update-ticks")
                        ? btnSec.getInt("update-ticks", 0)
                        : btnSec.getInt("updateTicks", 0);
                boolean updateOnClick = btnSec.getBoolean("update-on-click", btnSec.getBoolean("updateOnClick", false));

                Set<String> contexts = new LinkedHashSet<>();
                for (String ctx : btnSec.getStringList("visible-contexts")) {
                    if (ctx != null && !ctx.isBlank()) {
                        contexts.add(ctx.trim().toLowerCase(Locale.ROOT));
                    }
                }
                GuiItemSpec item = btnSec.has("item")
                        ? parseItem(btnSec.section("item"))
                        : (btnSec.has("material") ? parseItem(btnSec) : null);
                buttons.put(symbol, new GuiButtonSpec(
                        symbol, action, item, permission, contexts, clickSound,
                        clickThrottleMs, updateTicks, updateOnClick
                ));
                if (item != null) {
                    items.putIfAbsent(String.valueOf(symbol), item);
                }
            }
        }

        GuiItemSpec templateItem = root.has("template-item")
                ? parseItem(root.section("template-item"))
                : (root.has("template") ? parseItem(root.section("template")) : null);
        GuiItemSpec fillerItem = root.has("filler-item")
                ? parseItem(root.section("filler-item"))
                : (root.has("filler") ? parseItem(root.section("filler")) : items.get("#"));

        return new GuiLayoutConfig(id, title, layout, items, buttons, templateItem, fillerItem);
    }

    public static GuiItemSpec parseItem(ConfigSection sec) {
        String material = blankToNull(sec.getString("material", null));
        int amount = sec.getInt("amount", 1);
        String name = sec.has("name") ? sec.getString("name", null) : null;
        List<String> lore = sec.has("lore") ? sec.getStringList("lore") : List.of();
        boolean glow = sec.getBoolean("glow", false);
        boolean hideTooltip = sec.getBoolean("hide-tooltip", sec.getBoolean("hideTooltip", false));
        String itemModel = blankToNull(sec.getString("item-model", sec.getString("itemModel", null)));
        Integer customModelData = null;
        if (sec.has("custom-model-data")) {
            customModelData = sec.getInt("custom-model-data", 0);
        } else if (sec.has("customModelData")) {
            customModelData = sec.getInt("customModelData", 0);
        }
        String head = blankToNull(sec.getString("head", sec.getString("skull", null)));
        String color = blankToNull(sec.getString("color", null));
        List<String> itemFlags = sec.has("item-flags")
                ? sec.getStringList("item-flags")
                : (sec.has("itemFlags") ? sec.getStringList("itemFlags") : List.of());
        String clickSound = blankToNull(sec.getString("click-sound", sec.getString("clickSound", null)));

        return new GuiItemSpec(
                material, amount, name, lore, glow, hideTooltip,
                itemModel, customModelData, head, color, itemFlags, clickSound
        );
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
