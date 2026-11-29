package com.aether.gui.config;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Set;

/**
 * Declarative button binding associating a layout character symbol with an action ID, optional
 * item appearance, permission guard, optional context tags, click sound, and Sparrow-UI
 * performance controls (click throttle, periodic refresh, update-on-click).
 */
public record GuiButtonSpec(
        char symbol,
        @Nullable String action,
        @Nullable GuiItemSpec item,
        @Nullable String permission,
        Set<String> visibleContexts,
        @Nullable String clickSound,
        long clickThrottleMs,
        int updateTicks,
        boolean updateOnClick
) {
    public GuiButtonSpec {
        visibleContexts = visibleContexts == null ? Set.of() : Set.copyOf(visibleContexts);
        clickThrottleMs = Math.max(0L, clickThrottleMs);
        updateTicks = Math.max(0, updateTicks);
    }

    public GuiButtonSpec(char symbol, @Nullable String action, @Nullable GuiItemSpec item) {
        this(symbol, action, item, null, Set.of(), item != null ? item.clickSound() : null, 0L, 0, false);
    }

    public GuiButtonSpec(
            char symbol,
            @Nullable String action,
            @Nullable GuiItemSpec item,
            @Nullable String permission,
            Set<String> visibleContexts,
            @Nullable String clickSound
    ) {
        this(symbol, action, item, permission, visibleContexts, clickSound, 0L, 0, false);
    }

    public boolean isVisibleFor(@Nullable Player viewer, @Nullable String contextTag) {
        if (permission != null && !permission.isBlank() && (viewer == null || !viewer.hasPermission(permission))) {
            return false;
        }
        if (!visibleContexts.isEmpty()) {
            if (contextTag == null || contextTag.isBlank()) {
                return false;
            }
            return visibleContexts.contains(contextTag.toLowerCase(Locale.ROOT));
        }
        return true;
    }

    public @Nullable String resolvedClickSound() {
        if (clickSound != null && !clickSound.isBlank()) {
            return clickSound;
        }
        return item != null ? item.clickSound() : null;
    }
}
