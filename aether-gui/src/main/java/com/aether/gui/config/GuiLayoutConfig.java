package com.aether.gui.config;

import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative configuration for an entire YAML-driven chest menu (MiniMessage title, 9-char row
 * layout strings, keyed {@link GuiItemSpec} items, optional {@link GuiButtonSpec} bindings, and
 * optional template/filler items).
 */
public record GuiLayoutConfig(
        @Nullable String id,
        @Nullable String title,
        List<String> layout,
        Map<String, GuiItemSpec> items,
        Map<Character, GuiButtonSpec> buttons,
        @Nullable GuiItemSpec templateItem,
        @Nullable GuiItemSpec fillerItem
) {
    public GuiLayoutConfig {
        layout = layout != null ? List.copyOf(layout) : List.of();
        items = items != null ? Collections.unmodifiableMap(new LinkedHashMap<>(items)) : Map.of();
        buttons = buttons != null ? Collections.unmodifiableMap(new LinkedHashMap<>(buttons)) : Map.of();
    }

    public GuiLayoutConfig(@Nullable String title, List<String> layout, Map<String, GuiItemSpec> items) {
        this(null, title, layout, items, Map.of(), null, items != null ? items.get("#") : null);
    }

    public @Nullable GuiItemSpec item(String key) {
        return items.get(key);
    }

    public @Nullable GuiItemSpec item(char symbol) {
        GuiItemSpec direct = items.get(String.valueOf(symbol));
        if (direct != null) {
            return direct;
        }
        GuiButtonSpec btn = buttons.get(symbol);
        return btn != null ? btn.item() : null;
    }

    public @Nullable GuiButtonSpec button(char symbol) {
        return buttons.get(symbol);
    }

    public boolean containsSymbol(char symbol) {
        for (String row : layout) {
            if (row != null && row.indexOf(symbol) >= 0) {
                return true;
            }
        }
        return false;
    }

    public int countSymbol(char symbol) {
        int count = 0;
        for (String row : layout) {
            if (row == null) {
                continue;
            }
            for (int i = 0; i < row.length(); i++) {
                if (row.charAt(i) == symbol) {
                    count++;
                }
            }
        }
        return count;
    }
}
