package com.aether.gui.menu;

import com.aether.gui.item.GuiItemSpec;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable Aether declarative YAML menu blueprint parsed from YAML
 * ({@code title}, {@code title-update}, {@code options}, {@code events}, {@code layout}, {@code icons},
 * and optional menu-specific {@code extra} data).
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
        Map<Character, MenuIconSpec> icons,
        Map<String, Object> extra
) {
    public MenuSpec {
        titles = (titles != null && !titles.isEmpty()) ? List.copyOf(titles) : List.of(id);
        titleUpdateTicks = Math.max(0, titleUpdateTicks);
        minClickDelayMs = Math.max(0L, minClickDelayMs);
        openActions = openActions != null ? List.copyOf(openActions) : List.of();
        closeActions = closeActions != null ? List.copyOf(closeActions) : List.of();
        layout = layout != null ? List.copyOf(layout) : List.of();
        icons = icons != null ? Collections.unmodifiableMap(new LinkedHashMap<>(icons)) : Map.of();
        extra = extra != null ? Collections.unmodifiableMap(new LinkedHashMap<>(extra)) : Map.of();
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

    public long clickThrottleMs(long defaultMs) {
        return minClickDelayMs > 0 ? minClickDelayMs : defaultMs;
    }

    public @Nullable GuiItemSpec iconDisplay(char symbol) {
        MenuIconSpec icon = icons.get(symbol);
        return icon != null ? icon.display() : null;
    }

    public @Nullable String customTitle() {
        String primary = primaryTitle();
        return (primary != null && !primary.isBlank() && !primary.equals(id)) ? primary : null;
    }

    public List<String> extraStringList(String key) {
        Object val = extra.get(key);
        if (val instanceof List<?> list) {
            return list.stream()
                    .filter(e -> e != null)
                    .map(String::valueOf)
                    .toList();
        }
        return List.of();
    }

    public Map<String, String> extraStringMap(String key) {
        Object val = extra.get(key);
        if (val instanceof Map<?, ?> map) {
            Map<String, String> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    out.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                }
            }
            return Collections.unmodifiableMap(out);
        }
        return Map.of();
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

    public boolean hasSymbol(char symbol) {
        for (String row : layout) {
            if (row != null && row.indexOf(symbol) >= 0) {
                return true;
            }
        }
        return false;
    }

    public List<String> sanitizedLayoutList(List<String> fallback) {
        if (!layout.isEmpty() && layout.size() <= 6
                && layout.stream().allMatch(r -> r != null && r.length() == 9)) {
            return layout;
        }
        return fallback;
    }

    public static MenuSpec orFallback(
            @Nullable MenuSpec spec,
            String id,
            String fallbackTitle,
            long minClickDelayMs,
            Material defaultFiller,
            List<String> defaultRows
    ) {
        return spec != null ? spec : fallback(id, fallbackTitle, minClickDelayMs, defaultFiller, defaultRows);
    }

    public static MenuSpec fallback(
            String id,
            String fallbackTitle,
            long minClickDelayMs,
            Material defaultFiller,
            List<String> defaultRows
    ) {
        MenuIconSpec fillerIcon = new MenuIconSpec(
                '#', null, GuiItemSpec.filler(defaultFiller.name()),
                0, false, -1L, List.of(), Map.of(), null, java.util.Set.of()
        );
        return new MenuSpec(
                id,
                List.of(fallbackTitle),
                0,
                minClickDelayMs,
                false,
                false,
                List.of(),
                List.of(),
                defaultRows,
                Map.of('#', fillerIcon),
                Map.of()
        );
    }

    public String[] sanitizedLayout(List<String> fallback) {
        return sanitizedLayoutList(fallback).toArray(String[]::new);
    }
}
