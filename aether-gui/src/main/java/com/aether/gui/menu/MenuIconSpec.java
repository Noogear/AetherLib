package com.aether.gui.menu;

import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative icon definition supporting conditional priority sub-icons ({@code icons:}),
 * per-click-type action lists ({@code actions:}), periodic refresh ({@code update:}), click
 * throttle ({@code throttle:}), {@code refresh-on-click}, bulk data sources ({@code source:},
 * {@code empty-icon:}, {@code lore-mode:}), and virtual inventory slots ({@code slot-type: virtual-inventory}).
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
        @Nullable String source,
        @Nullable Character emptyIcon,
        boolean appendLore,
        @Nullable String slotType,
        @Nullable String inventoryId,
        @Nullable String visibleIf,
        @Nullable String extensionRef
) {
    /**
     * Backward-compatible 14-argument constructor without {@code visibleIf} or {@code extensionRef}.
     */
    public MenuIconSpec(
            char symbol,
            @Nullable String condition,
            @Nullable GuiItemSpec display,
            int updateTicks,
            boolean refreshOnClick,
            long throttleMs,
            List<MenuIconSpec> subIcons,
            Map<String, List<String>> actions,
            @Nullable String permission,
            @Nullable String source,
            @Nullable Character emptyIcon,
            boolean appendLore,
            @Nullable String slotType,
            @Nullable String inventoryId
    ) {
        this(symbol, condition, display, updateTicks, refreshOnClick, throttleMs, subIcons, actions,
                permission, source, emptyIcon, appendLore, slotType, inventoryId, null, null);
    }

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
        source = (source == null || source.isBlank()) ? null : source.trim().toLowerCase(java.util.Locale.ROOT);
        slotType = (slotType == null || slotType.isBlank()) ? null : slotType.trim().toLowerCase(java.util.Locale.ROOT);
        inventoryId = (inventoryId == null || inventoryId.isBlank()) ? null : inventoryId.trim().toLowerCase(java.util.Locale.ROOT);
        visibleIf = (visibleIf == null || visibleIf.isBlank()) ? null : visibleIf.trim();
        if (extensionRef == null || extensionRef.isBlank()) {
            extensionRef = null;
        } else {
            String trimmedExt = extensionRef.trim();
            if (trimmedExt.startsWith("@ext:")) {
                trimmedExt = trimmedExt.substring(5).trim();
            }
            extensionRef = trimmedExt.isEmpty() ? null : trimmedExt.toLowerCase(java.util.Locale.ROOT);
        }
    }

    public boolean isDataSource() {
        return source != null;
    }

    public boolean isExtensionSource() {
        return source != null && ("extensions".equals(source) || source.startsWith("ext:"));
    }

    public boolean isPinnedExtension() {
        return extensionRef != null;
    }

    public boolean isVirtualInventory() {
        return "virtual-inventory".equals(slotType);
    }

    public boolean isVisibleFor(@Nullable Player viewer) {
        return permission == null || permission.isBlank() || (viewer != null && viewer.hasPermission(permission));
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
        if (source != null || slotType != null || extensionRef != null) return false;
        if (condition != null && !condition.isBlank()) return false;
        if (visibleIf != null && !visibleIf.isBlank()) return false;
        if (permission != null && !permission.isBlank()) return false;
        if (!subIcons.isEmpty()) return false;
        if (updateTicks > 0 || refreshOnClick) return false;
        if (hasActions()) return false;
        return isDisplayStatic(display);
    }

    public static boolean isDisplayStatic(@Nullable GuiItemSpec spec) {
        return GuiItems.isDisplayStatic(spec);
    }

    /**
     * Split representation of a compact icon spec ({@code "MATERIAL"}, {@code "MATERIAL|..."}, or
     * {@code "head:..."} / {@code "base64:..."} / {@code "player:..."}).
     */
    public record IconParts(String material, String head) {
    }

    public static IconParts splitIconSpec(@Nullable String iconSpec, String fallbackMaterial) {
        String fb = (fallbackMaterial == null || fallbackMaterial.isBlank()) ? "STONE" : fallbackMaterial.trim();
        if (iconSpec == null || iconSpec.isBlank()) {
            return new IconParts(fb, "");
        }
        String trimmed = iconSpec.trim();
        if (trimmed.startsWith("head:") || trimmed.startsWith("base64:") || trimmed.startsWith("player:")) {
            return new IconParts("PLAYER_HEAD", trimmed);
        }
        int pipe = trimmed.indexOf('|');
        String mat = pipe > 0 ? trimmed.substring(0, pipe).trim() : trimmed;
        return new IconParts(mat.isEmpty() ? fb : mat, "");
    }
}
