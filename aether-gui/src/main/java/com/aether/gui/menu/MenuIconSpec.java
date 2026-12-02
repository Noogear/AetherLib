package com.aether.gui.menu;

import com.aether.gui.item.GuiItemSpec;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.bukkit.entity.Player;
import java.util.Map;
import java.util.Set;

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
        Map<String, List<String>> actions,
        @Nullable String permission,
        Set<String> visibleJobs
) {
    public MenuIconSpec {
        updateTicks = Math.max(0, updateTicks);
        throttleMs = Math.max(-1L, throttleMs);
        subIcons = subIcons != null ? List.copyOf(subIcons) : List.of();
        visibleJobs = visibleJobs != null ? Set.copyOf(visibleJobs) : Set.of();
        if (actions != null && !actions.isEmpty()) {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            actions.forEach((k, v) -> copy.put(k, v != null ? List.copyOf(v) : List.of()));
            actions = Collections.unmodifiableMap(copy);
        } else {
            actions = Map.of();
        }
    }

    public boolean isVisibleFor(Player viewer, @Nullable String jobId, @Nullable String strategyId) {
        if (permission != null && !permission.isBlank() && !viewer.hasPermission(permission)) {
            return false;
        }
        if (!visibleJobs.isEmpty()) {
            String j = jobId != null ? jobId.toLowerCase(Locale.ROOT) : "";
            String s = strategyId != null ? strategyId.toLowerCase(Locale.ROOT) : "";
            return visibleJobs.contains(j) || visibleJobs.contains(s);
        }
        return true;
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

    /**
     * Returns {@code true} only when the display specification contains no viewer-dependent
     * placeholders ({@code {key}}, {@code %papi%}) and no viewer-dependent skull head
     * ({@code mirror}, {@code <owner>}, {@code <viewer>}).
     */
    public static boolean isDisplayStatic(@Nullable GuiItemSpec spec) {
        if (spec == null) return true;
        if (isDynamicHead(spec.head())) return false;
        if (containsDynamicToken(spec.name())) return false;
        for (String line : spec.lore()) {
            if (containsDynamicToken(line)) return false;
        }
        return true;
    }

    private static boolean isDynamicHead(@Nullable String head) {
        if (head == null || head.isBlank()) {
            return false;
        }
        if (containsDynamicToken(head)) {
            return true;
        }
        String lower = head.trim().toLowerCase(Locale.ROOT);
        return lower.equals("mirror") || lower.equals("<owner>") || lower.equals("<viewer>");
    }

    private static boolean containsDynamicToken(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (text.indexOf('{') >= 0) {
            return true;
        }
        int firstPct = text.indexOf('%');
        return firstPct >= 0 && text.indexOf('%', firstPct + 1) > firstPct;
    }
}
