package com.aether.gui.dialog;

import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.prompt.DialogAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Predicate;

/** Opens native text dialogs and declarative confirmations. */
public final class InteractionPromptService {
    public record QuickPreset(String value, Component label) {}

    public record TextPromptSpec(
            Component title,
            Component prompt,
            String initial,
            Component submit,
            Component cancel,
            List<QuickPreset> presets,
            Predicate<String> onSubmit,
            @Nullable Runnable onCancel
    ) {
        public TextPromptSpec {
            presets = presets != null ? List.copyOf(presets) : List.of();
        }

        public TextPromptSpec(
                Component title, Component prompt, String initial, Component submit, Component cancel,
                Predicate<String> onSubmit, @Nullable Runnable onCancel
        ) {
            this(title, prompt, initial, submit, cancel, List.of(), onSubmit, onCancel);
        }
    }

    private final Plugin plugin;
    private final DialogAdapter dialog;
    private final MenuRegistry registry;

    public InteractionPromptService(Plugin plugin, DialogAdapter dialog, MenuRegistry registry) {
        this.plugin = plugin;
        this.dialog = dialog;
        this.registry = registry;
    }

    public void openText(@Nullable Window parent, Player viewer, TextPromptSpec spec) {
        showTextDialog(parent, viewer, spec, spec.initial());
    }

    private void showTextDialog(@Nullable Window parent, Player viewer, TextPromptSpec spec, String initial) {
        Component effectivePrompt = spec.prompt();
        if (!spec.presets().isEmpty()) {
            Component hint = Component.newline();
            for (int i = 0; i < spec.presets().size(); i++) {
                QuickPreset p = spec.presets().get(i);
                if (i > 0) hint = hint.append(Component.text("  |  ", NamedTextColor.DARK_GRAY));
                hint = hint.append(p.label()).append(Component.text(" (" + p.value() + ")", NamedTextColor.GRAY));
            }
            effectivePrompt = effectivePrompt.append(hint);
        }
        dialog.showTextInput(plugin, viewer, spec.title(), effectivePrompt, initial, spec.submit(), spec.cancel(),
                options(spec.onCancel()), typed -> {
                    if (!spec.onSubmit().test(normalize(typed))) {
                        viewer.getScheduler().run(plugin, task -> showTextDialog(parent, viewer, spec, typed), null);
                    }
                });
    }

    public boolean openConfirm(@Nullable Window parent, Player viewer, MenuSession caller, String action,
                               Component title, Component body, boolean destructive) {
        MenuSession session = caller.child()
                .args(List.of(action, "", "", destructive ? "danger" : "normal"))
                .componentVar("1", title)
                .componentVar("2", body)
                .build();
        return registry.openOrNavigate("confirm", parent, viewer, session);
    }

    private static DialogAdapter.DialogOptions options(@Nullable Runnable onCancel) {
        return DialogAdapter.DialogOptions.DEFAULT.withOnCancel(onCancel)
                .withCanCloseWithEscape(onCancel == null);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
