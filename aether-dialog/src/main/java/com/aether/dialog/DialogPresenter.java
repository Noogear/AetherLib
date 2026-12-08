package com.aether.dialog;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Abstraction over Paper 26.3+ native {@code Dialog} API for confirmation, text/number/boolean
 * inputs, choice lists, and multi-field forms.
 */
public interface DialogPresenter {

    default List<net.kyori.adventure.text.event.ClickEvent> choiceClicks(Plugin plugin, Player player, int count,
            Duration lifetime, java.util.function.IntConsumer callback) {
        return List.of();
    }

    record ChoiceOption(String id, Component label) {
    }

    record ItemPreview(ItemStack item, @Nullable Component description, boolean showDecorations, boolean showTooltip) {
        public ItemPreview {
            item = item.clone();
        }
    }

    record QuickAction(String id, Component label) {
    }

    record DialogOptions(
            int maxLength,
            int columns,
            Duration lifetime,
            boolean canCloseWithEscape,
            @Nullable Runnable onCancel,
            @Nullable ItemPreview itemPreview
    ) {
        public static final DialogOptions DEFAULT = new DialogOptions(
                128, 0, Duration.ofMinutes(5), true, null, null
        );

        public DialogOptions(int maxLength, int columns, Duration lifetime, boolean canCloseWithEscape, @Nullable Runnable onCancel) {
            this(maxLength, columns, lifetime, canCloseWithEscape, onCancel, null);
        }

        public DialogOptions {
            maxLength = Math.max(1, maxLength);
            columns = Math.max(0, columns);
            lifetime = (lifetime != null && !lifetime.isNegative() && !lifetime.isZero())
                    ? lifetime : Duration.ofMinutes(5);
        }

        public DialogOptions withMaxLength(int maxLen) {
            return new DialogOptions(maxLen, columns, lifetime, canCloseWithEscape, onCancel, itemPreview);
        }

        public DialogOptions withColumns(int cols) {
            return new DialogOptions(maxLength, cols, lifetime, canCloseWithEscape, onCancel, itemPreview);
        }

        public DialogOptions withOnCancel(@Nullable Runnable cancel) {
            return new DialogOptions(maxLength, columns, lifetime, canCloseWithEscape, cancel, itemPreview);
        }

        public DialogOptions withCanCloseWithEscape(boolean allow) {
            return new DialogOptions(maxLength, columns, lifetime, allow, onCancel, itemPreview);
        }

        public DialogOptions withLifetime(Duration newLifetime) {
            return new DialogOptions(maxLength, columns, newLifetime, canCloseWithEscape, onCancel, itemPreview);
        }

        public DialogOptions withItemPreview(@Nullable ItemStack item, @Nullable Component description) {
            ItemPreview preview = (item != null && !item.getType().isAir())
                    ? new ItemPreview(item, description, true, true) : null;
            return new DialogOptions(maxLength, columns, lifetime, canCloseWithEscape, onCancel, preview);
        }
    }

    record SelectOption(String id, Component label, boolean initial) {
        public SelectOption(String id, Component label) {
            this(id, label, false);
        }
    }

    sealed interface FormField permits TextField, NumberRangeField, BooleanField, SelectField {
        String key();
        Component label();
    }

    record TextField(String key, Component label, String initial, int maxLength) implements FormField {
        public TextField(String key, Component label, String initial) {
            this(key, label, initial, 128);
        }
    }

    record NumberRangeField(String key, Component label, float min, float max, float initial, float step) implements FormField {
    }

    record BooleanField(String key, Component label, boolean initial) implements FormField {
    }

    record SelectField(String key, Component label, List<SelectOption> options) implements FormField {
        public SelectField {
            options = options != null ? List.copyOf(options) : List.of();
        }
    }

    default void showConfirm(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            Runnable onConfirm
    ) {
        showConfirm(plugin, player, title, body, yesLabel, noLabel, DialogOptions.DEFAULT, onConfirm);
    }

    void showConfirm(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            DialogOptions options,
            Runnable onConfirm
    );

    default void showTextInput(
            Plugin plugin,
            Player player,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Consumer<String> onSubmit
    ) {
        showTextInput(plugin, player, title, prompt, initial, submitLabel, cancelLabel, DialogOptions.DEFAULT, onSubmit);
    }

    void showTextInput(
            Plugin plugin,
            Player player,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            DialogOptions options,
            Consumer<String> onSubmit
    );

    default void showChoiceList(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            List<ChoiceOption> options,
            Consumer<String> onSelect
    ) {
        showChoiceList(plugin, player, title, body, options, DialogOptions.DEFAULT, onSelect);
    }

    void showChoiceList(
            Plugin plugin,
            Player player,
            Component title,
            Component body,
            List<ChoiceOption> options,
            DialogOptions dialogOptions,
            Consumer<String> onSelect
    );

    void showNumberInput(Plugin plugin, Player player, Component title, Component prompt,
                         float min, float max, float initial, float step,
                         Component submitLabel, Component cancelLabel, DialogOptions options, Consumer<Float> onSubmit);

    void showBooleanInput(Plugin plugin, Player player, Component title, Component prompt, boolean initial,
                          Component submitLabel, Component cancelLabel, DialogOptions options, Consumer<Boolean> onSubmit);

    void showForm(Plugin plugin, Player player, Component title, @Nullable Component body, List<FormField> fields,
                  Component submitLabel, Component cancelLabel, DialogOptions options, Consumer<Map<String, Object>> onSubmit);

    void showActionForm(Plugin plugin, Player player, Component title, @Nullable Component body, List<FormField> fields,
                        List<QuickAction> quickActions, Component submitLabel, Component cancelLabel,
                        DialogOptions options, java.util.function.BiConsumer<String, Map<String, Object>> onAction);
}
