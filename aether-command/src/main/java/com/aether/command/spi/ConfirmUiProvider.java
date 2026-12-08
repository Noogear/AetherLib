package com.aether.command.spi;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Optional UI hook invoked by {@code @Confirm} to present a native Paper
 * Paper 26.3+ confirmation Dialog before falling back to clickable MiniMessage chat confirmation.
 */
@FunctionalInterface
public interface ConfirmUiProvider {

    /**
     * Attempts to show a confirmation UI for {@code player}.
     *
     * @return {@code true} if handled by the UI provider; {@code false} to fall back to chat confirmation
     */
    boolean showConfirm(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            int timeoutSeconds,
            Runnable onConfirm
    );

    default boolean showConfirm(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            int timeoutSeconds,
            Runnable onConfirm,
            @org.jetbrains.annotations.Nullable Runnable onCancel
    ) {
        return showConfirm(plugin, player, title, body, yesLabel, noLabel, timeoutSeconds, onConfirm);
    }
}
