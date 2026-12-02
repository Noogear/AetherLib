package com.aether.gui.dialog;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.function.Consumer;

/**
 * Abstraction over Paper 1.21.8+ native {@code Dialog} API for confirmation, text input, and choice prompts.
 */
public interface DialogAdapter {

    record ChoiceOption(String id, Component label) {
    }

    void showConfirm(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            Runnable onConfirm
    );

    void showTextInput(
            Plugin plugin,
            Player player,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Consumer<String> onSubmit
    );

    void showChoiceList(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            List<ChoiceOption> options,
            Consumer<String> onSelect
    );
}
