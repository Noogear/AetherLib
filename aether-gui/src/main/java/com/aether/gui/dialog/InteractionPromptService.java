package com.aether.gui.dialog;

import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.action.ActionResult;
import com.aether.dialog.DeclarativeDialogHost;
import com.aether.dialog.DialogModule;
import com.aether.dialog.DialogRegistry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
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
    private final MenuRegistry registry;
    private DeclarativeDialogHost dialogs;

    public InteractionPromptService(Plugin plugin, MenuRegistry registry) {
        this.plugin = plugin;
        this.registry = registry;
    }

    public void openText(@Nullable Window parent, Player viewer, TextPromptSpec spec) {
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
        var args = new HashMap<String, Object>();
        args.put("title", spec.title());
        args.put("prompt", effectivePrompt);
        args.put("initial", spec.initial() == null ? "" : spec.initial());
        args.put("submit_label", spec.submit());
        args.put("cancel_label", spec.cancel());
        args.put("submit", spec.onSubmit());
        Runnable cancelAction = spec.onCancel();
        if (cancelAction == null && parent != null) {
            cancelAction = () -> {
                if (viewer.isOnline()) parent.open();
            };
        }
        if (cancelAction != null) args.put("cancel", cancelAction);
        if (parent != null) {
            var session = new com.aether.dialog.DialogSession(args, () -> {
                if (viewer.isOnline()) parent.open();
            });
            dialogs().open(viewer, "text_prompt", session);
        } else {
            dialogs().open(viewer, "text_prompt", args);
        }
    }

    public void openChoice(Player viewer, Component title, Component body, List<DialogRegistry.Option> choices,
                           Consumer<String> submit) {
        if (choices.isEmpty()) return;
        var rows = choices.stream().map(option -> Map.<String, Object>of("id", option.id(), "label", option.label())).toList();
        dialogs().open(viewer, "choice_prompt", Map.of("title", title, "body", body,
                "choices", rows, "choose", submit));
    }

    private synchronized DeclarativeDialogHost dialogs() {
        if (dialogs != null) return dialogs;
        var directory = plugin.getDataFolder().toPath().resolve("settings").resolve("shared-dialogs");
        try {
            java.nio.file.Files.createDirectories(directory);
            for (String id : List.of("text_prompt", "choice_prompt")) {
                var file = directory.resolve(id + ".yml");
                if (java.nio.file.Files.exists(file)) continue;
                try (var input = InteractionPromptService.class.getResourceAsStream("/aether/gui/prompts/" + id + ".yml")) {
                    if (input == null) throw new java.io.IOException("Missing prompt template " + id);
                    java.nio.file.Files.copy(input, file);
                } catch (java.nio.file.FileAlreadyExistsException ignored) {
                    // Another menu host seeded the same template.
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        var host = DialogModule.host(plugin, directory, registry.messages());
        host.registry().requireDialog("text_prompt");
        host.registry().requireDialog("choice_prompt");
        host.registry().registerActionHandle("prompt:submit", context -> {
            @SuppressWarnings("unchecked")
            var handler = (Predicate<String>) context.value("submit");
            if (!handler.test(context.submission().require("value", String.class).strip())) context.redraw();
            return ActionResult.CONTINUE;
        });
        host.registry().registerActionHandle("prompt:cancel", context -> {
            if (context.value("cancel") instanceof Runnable callback) callback.run();
            return ActionResult.CONTINUE;
        });
        host.registry().registerActionHandle("prompt:choose", context -> {
            @SuppressWarnings("unchecked")
            var handler = (Consumer<String>) context.value("choose");
            handler.accept(context.variable("row.argument"));
            return ActionResult.CONTINUE;
        });
        host.registry().registerDataSourceHandle("prompt:choices", context -> {
            @SuppressWarnings("unchecked")
            var rows = (List<Map<String, Object>>) context.value("choices");
            return rows;
        });
        var diagnostics = host.reload();
        if (diagnostics.hasErrors()) {
            host.close();
            throw new IllegalStateException(diagnostics.formatAll());
        }
        dialogs = host;
        return host;
    }

    public boolean openConfirm(@Nullable Window parent, Player viewer, MenuSession caller, String action,
                               Component title, Component body, boolean destructive) {
        MenuSession session = caller.child()
                .args(List.of(action, "", "", destructive ? "danger" : "normal"))
                .componentVar("1", title)
                .componentVar("2", body)
                .build();
        return registry.openDialogConfirmation(parent, viewer, session);
    }
}
