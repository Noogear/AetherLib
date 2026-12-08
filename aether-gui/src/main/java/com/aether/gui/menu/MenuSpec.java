package com.aether.gui.menu;

import com.aether.action.ReactionSpec;
import com.aether.item.GuiItemSpec;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable Aether declarative YAML menu blueprint
 * ({@code title}, {@code title-update}, {@code options}, {@code events}, single or multi-page/multi-tab
 * {@code layout}, shared {@code icons} pool, and optional menu-specific {@code extra} data).
 */
public record MenuSpec(
        String id,
        List<String> titles,
        int titleUpdateTicks,
        long minClickDelayMs,
        boolean backOnClose,
        List<ReactionSpec> openActions,
        List<ReactionSpec> closeActions,
        List<String> layout,
        Map<Character, MenuIconSpec> icons,
        Map<String, Object> extra,
        MenuType type,
        Map<String, List<String>> layouts,
        String defaultLayout,
        RenderType renderType,
        @Nullable DialogSpec dialog
) {
    public enum RenderType { WINDOW, DIALOG }

    public record DialogSpec(String body, char yesIcon, char noIcon, @Nullable String destructiveIf) {}

    public enum MenuType {
        CHEST(9, 1, 6),
        HOPPER(5, 1, 1),
        DISPENSER(3, 3, 3),
        DROPPER(3, 3, 3);

        private final int expectedWidth;
        private final int minRows;
        private final int maxRows;

        MenuType(int expectedWidth, int minRows, int maxRows) {
            this.expectedWidth = expectedWidth;
            this.minRows = minRows;
            this.maxRows = maxRows;
        }

        public int expectedWidth() {
            return expectedWidth;
        }

        public int minRows() {
            return minRows;
        }

        public int maxRows() {
            return maxRows;
        }

        public static MenuType parse(@Nullable String raw, MenuType fallback) {
            MenuType def = fallback != null ? fallback : CHEST;
            if (raw == null || raw.isBlank()) {
                return def;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
            return switch (norm) {
                case "CHEST", "NORMAL", "GENERIC" -> CHEST;
                case "HOPPER" -> HOPPER;
                case "DISPENSER" -> DISPENSER;
                case "DROPPER" -> DROPPER;
                default -> def;
            };
        }
    }

    public MenuSpec {
        titles = (titles != null && !titles.isEmpty()) ? List.copyOf(titles) : List.of(id);
        titleUpdateTicks = Math.max(0, titleUpdateTicks);
        minClickDelayMs = Math.max(0L, minClickDelayMs);
        openActions = openActions != null ? List.copyOf(openActions) : List.of();
        closeActions = closeActions != null ? List.copyOf(closeActions) : List.of();
        icons = icons != null ? Collections.unmodifiableMap(new LinkedHashMap<>(icons)) : Map.of();
        extra = extra != null ? Collections.unmodifiableMap(new LinkedHashMap<>(extra)) : Map.of();
        type = type != null ? type : MenuType.CHEST;
        renderType = renderType != null ? renderType : RenderType.WINDOW;

        Map<String, List<String>> normLayouts = new LinkedHashMap<>();
        if (layouts != null && !layouts.isEmpty()) {
            layouts.forEach((k, rows) -> {
                if (k != null && !k.isBlank() && rows != null) {
                    normLayouts.put(k.trim().toLowerCase(Locale.ROOT), List.copyOf(rows));
                }
            });
        }
        if (normLayouts.isEmpty() && layout != null && !layout.isEmpty()) {
            normLayouts.put("0", List.copyOf(layout));
        }
        layouts = Collections.unmodifiableMap(normLayouts);

        String requestedDefault = (defaultLayout != null && !defaultLayout.isBlank())
                ? defaultLayout.trim().toLowerCase(Locale.ROOT)
                : null;
        if (requestedDefault != null && layouts.containsKey(requestedDefault)) {
            defaultLayout = requestedDefault;
        } else {
            defaultLayout = layouts.isEmpty() ? null : layouts.keySet().iterator().next();
        }
        layout = defaultLayout != null
                ? layouts.getOrDefault(defaultLayout, List.of())
                : (layout != null ? List.copyOf(layout) : List.of());
    }

    public boolean isMultiLayout() {
        return layouts.size() > 1;
    }

    public List<String> layoutRows(String layoutId) {
        if (layoutId == null || layoutId.isBlank()) {
            return layout;
        }
        return layouts.getOrDefault(layoutId.trim().toLowerCase(Locale.ROOT), layout);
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
        return countSymbolInRows(layout, symbol);
    }

    public int countSymbol(String layoutId, char symbol) {
        return countSymbolInRows(layoutRows(layoutId), symbol);
    }

    public static int countSymbolInRows(List<String> rows, char symbol) {
        int count = 0;
        for (String row : rows) {
            if (row == null) continue;
            for (int i = 0; i < row.length(); i++) {
                if (row.charAt(i) == symbol) count++;
            }
        }
        return count;
    }

    public static boolean rowsContainSymbol(List<String> rows, char symbol) {
        for (String row : rows) {
            if (row != null && row.indexOf(symbol) >= 0) {
                return true;
            }
        }
        return false;
    }

    public boolean hasSymbol(char symbol) {
        for (List<String> rows : layouts.values()) {
            if (rowsContainSymbol(rows, symbol)) {
                return true;
            }
        }
        return false;
    }

    boolean hasValidLayout() {
        if (renderType == RenderType.DIALOG && layouts.isEmpty()) {
            return true;
        }
        if (layouts.isEmpty()) {
            return false;
        }
        int expectedRows = -1;
        for (List<String> rows : layouts.values()) {
            if (rows.size() < type.minRows() || rows.size() > type.maxRows()) {
                return false;
            }
            if (!rows.stream().allMatch(row -> row != null && row.length() == type.expectedWidth())) {
                return false;
            }
            if (expectedRows < 0) {
                expectedRows = rows.size();
            } else if (rows.size() != expectedRows) {
                return false;
            }
        }
        return true;
    }

    String layoutError() {
        return "Menu '" + id + "' (" + type + ") requires " + type.minRows() + "–" + type.maxRows()
                + " rows of " + type.expectedWidth() + " slots each (multi-layout pages must share identical row count)";
    }

    public List<String> sanitizedLayoutList(List<String> fallback) {
        return hasValidLayout() ? layout : fallback;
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
                0, false, -1L, List.of(), Map.of(), null,
                null, null, false, null, null, null, null
        );
        return new MenuSpec(
                id,
                List.of(fallbackTitle),
                0,
                minClickDelayMs,
                false,
                List.of(),
                List.of(),
                defaultRows,
                Map.of('#', fillerIcon),
                Map.of(),
                MenuType.CHEST, null, null, RenderType.WINDOW, null
        );
    }

    public String[] sanitizedLayout(List<String> fallback) {
        return sanitizedLayoutList(fallback).toArray(String[]::new);
    }
}
