package com.aether.gui.menu;

import com.aether.gui.item.GuiItemSpec;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative icon definition supporting conditional priority sub-icons ({@code icons:}),
 * per-click-type action lists ({@code actions:}), periodic refresh ({@code update:}), click
 * throttle ({@code throttle:}), and {@code refresh-on-click}.
 */
public record MenuIconSpec(
        char symbol,
        @Nullable String condition,
        @Nullable GuiItemSpec display,
        int updateTicks,
        boolean refreshOnClick,
        long throttleMs,
        List<MenuIconSpec> subIcons,
        Map<String, List<String>> actions
) {
    public MenuIconSpec {
        updateTicks = Math.max(0, updateTicks);
        throttleMs = Math.max(-1L, throttleMs);
        subIcons = subIcons != null ? List.copyOf(subIcons) : List.of();
        if (actions != null && !actions.isEmpty()) {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            actions.forEach((k, v) -> copy.put(k, v != null ? List.copyOf(v) : List.of()));
            actions = Collections.unmodifiableMap(copy);
        } else {
            actions = Map.of();
        }
    }

    public boolean hasActions() {
        if (!actions.isEmpty()) {
            return true;
        }
        for (MenuIconSpec sub : subIcons) {
            if (sub.hasActions()) {
                return true;
            }
        }
        return false;
    }

    public boolean isPureStaticDisplay() {
        if (condition != null && !condition.isBlank()) return false;
        if (!subIcons.isEmpty()) return false;
        if (updateTicks > 0 || refreshOnClick) return false;
        if (hasActions()) return false;
        return isDisplayStatic(display);
    }

    public static boolean isDisplayStatic(@Nullable GuiItemSpec spec) {
        if (spec == null) return true;
        if (spec.head() != null && spec.head().indexOf('{') >= 0) return false;
        if (spec.name() != null && spec.name().indexOf('{') >= 0) return false;
        for (String line : spec.lore()) {
            if (line != null && line.indexOf('{') >= 0) return false;
        }
        return true;
    }
}
