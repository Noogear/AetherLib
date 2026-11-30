package com.aether.gui.menu;

import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable Aether declarative YAML menu blueprint parsed from YAML
 * ({@code title}, {@code title-update}, {@code options}, {@code events}, {@code layout}, {@code icons}).
 */
public record MenuSpec(
        String id,
        List<String> titles,
        int titleUpdateTicks,
        long minClickDelayMs,
        boolean backOnClose,
        boolean sharedPane,
        List<String> openActions,
        List<String> closeActions,
        List<String> layout,
        Map<Character, MenuIconSpec> icons
) {
    public MenuSpec {
        titles = (titles != null && !titles.isEmpty()) ? List.copyOf(titles) : List.of(id);
        titleUpdateTicks = Math.max(0, titleUpdateTicks);
        minClickDelayMs = Math.max(0L, minClickDelayMs);
        openActions = openActions != null ? List.copyOf(openActions) : List.of();
        closeActions = closeActions != null ? List.copyOf(closeActions) : List.of();
        layout = layout != null ? List.copyOf(layout) : List.of();
        icons = icons != null ? Collections.unmodifiableMap(new LinkedHashMap<>(icons)) : Map.of();
    }

    public String primaryTitle() {
        return titles.getFirst();
    }

    public boolean hasAnimatedTitle() {
        return titles.size() > 1 && titleUpdateTicks > 0;
    }

    public @Nullable MenuIconSpec icon(char symbol) {
        return icons.get(symbol);
    }

    public int countSymbol(char symbol) {
        int count = 0;
        for (String row : layout) {
            if (row == null) continue;
            for (int i = 0; i < row.length(); i++) {
                if (row.charAt(i) == symbol) count++;
            }
        }
        return count;
    }
}
