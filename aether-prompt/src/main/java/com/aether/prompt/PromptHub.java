package com.aether.prompt;

import com.aether.text.SafeMiniMessage;
import com.aether.text.SafeProfile;
import com.aether.text.SanitizedText;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Sparrow-free interactive prompt hub automatically using Paper 1.21.8+ native {@link DialogAdapter}
 * when available and falling back gracefully to {@link ChatPromptManager}.
 */
public final class PromptHub {

    private static final String DIALOG_CLASS = "io.papermc.paper.dialog.Dialog";
    private static final String DIALOG_BACKEND_CLASS = "com.aether.prompt.PaperDialogBackend";

    private static volatile boolean probed;
    private static volatile @Nullable DialogAdapter cachedDialogAdapter;

    private PromptHub() {
    }

    public static @Nullable DialogAdapter loadPaperDialogAdapter() {
        if (probed) {
            return cachedDialogAdapter;
        }
        DialogAdapter loaded = null;
        try {
            Class.forName(DIALOG_CLASS);
            Class<?> impl = Class.forName(DIALOG_BACKEND_CLASS);
            loaded = (DialogAdapter) impl.getDeclaredConstructor().newInstance();
        } catch (Throwable ignored) {
        }
        cachedDialogAdapter = loaded;
        probed = true;
        return loaded;
    }

    public static boolean isNativeDialogAvailable() {
        return loadPaperDialogAdapter() != null;
    }

    public static boolean showDialogConfirmIfAvailable(
            Plugin plugin,
            @Nullable DialogAdapter adapter,
            Player player,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            @Nullable DialogAdapter.DialogOptions options,
            Runnable onConfirm
    ) {
        DialogAdapter effective = adapter != null ? adapter : loadPaperDialogAdapter();
        if (effective == null) {
            return false;
        }
        effective.showConfirm(plugin, player, title, body, yesLabel, noLabel,
                options != null ? options : DialogAdapter.DialogOptions.DEFAULT, onConfirm);
        return true;
    }

    public static void openTextInput(
            Plugin plugin,
            @Nullable DialogAdapter dialogAdapter,
            ChatPromptManager chatPrompts,
            boolean preferDialog,
            Player player,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Component chatPromptMessage,
            Component chatCancelledMessage,
            @Nullable Runnable onCancel,
            Consumer<String> onSubmit
    ) {
        DialogAdapter effective = dialogAdapter != null ? dialogAdapter : (preferDialog ? loadPaperDialogAdapter() : null);
        if (effective != null && preferDialog) {
            DialogAdapter.DialogOptions opts = onCancel != null
                    ? DialogAdapter.DialogOptions.DEFAULT.withOnCancel(onCancel)
                    : DialogAdapter.DialogOptions.DEFAULT;
            effective.showTextInput(plugin, player, title, prompt, initial, submitLabel, cancelLabel, opts, onSubmit);
            return;
        }
        chatPrompts.prompt(player, chatPromptMessage, chatCancelledMessage, onCancel, onSubmit);
    }

    public static void openSafeTextInput(
            Plugin plugin,
            @Nullable DialogAdapter dialogAdapter,
            ChatPromptManager chatPrompts,
            boolean preferDialog,
            Player player,
            SafeProfile profile,
            int minVisibleLength,
            int maxVisibleLength,
            int maxRawLength,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Component chatPromptMessage,
            Component chatCancelledMessage,
            @Nullable Runnable onCancel,
            Consumer<SanitizedText> onValid,
            @Nullable BiConsumer<Player, SafeMiniMessage.ParseOutcome> onInvalid
    ) {
        openTextInput(
                plugin, dialogAdapter, chatPrompts, preferDialog, player,
                title, prompt, initial, submitLabel, cancelLabel,
                chatPromptMessage, chatCancelledMessage, onCancel,
                raw -> {
                    SafeMiniMessage.ParseOutcome outcome = SafeMiniMessage.parseAndValidate(
                            profile, raw, minVisibleLength, maxVisibleLength, maxRawLength
                    );
                    if (outcome.isOk() && outcome.text() != null) {
                        onValid.accept(outcome.text());
                    } else if (onInvalid != null) {
                        onInvalid.accept(player, outcome);
                    }
                }
        );
    }
}
