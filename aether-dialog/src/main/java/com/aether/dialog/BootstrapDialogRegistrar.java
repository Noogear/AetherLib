package com.aether.dialog;

import com.aether.config.paper.MessageBundle;
import com.aether.dialog.ast.DialogSpec.QuickAction;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import io.papermc.paper.registry.event.RegistryEvents;
import io.papermc.paper.registry.keys.DialogKeys;
import io.papermc.paper.registry.keys.tags.DialogTagKeys;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

public final class BootstrapDialogRegistrar {
    public static void register(BootstrapContext context, Path directory, String namespace) {
        register(context, directory, namespace, null);
    }

    public static void register(BootstrapContext context, Path directory, String namespace, MessageBundle messages) {
        register(context, directory, namespace, messages, null);
    }

    public static void register(BootstrapContext context, Path directory, String namespace, MessageBundle messages,
                                java.util.function.Consumer<DialogRegistry> customizer) {
        DialogRegistry registry = new DialogRegistry(messages);
        if (customizer != null) customizer.accept(registry);
        var result = new DialogDirectoryLoader(new DialogParser(registry.actionEngine().actions())).load(directory);
        if (!result.diagnostics().hasErrors()) {
            new DialogValidatorEngine(registry, result, directory, true).validate();
        }
        if (result.diagnostics().hasErrors()) throw new IllegalArgumentException(result.diagnostics().formatAll());
        var snapshot = new DialogRegistry.Snapshot(Map.of(), result.templates());
        var lifecycle = context.getLifecycleManager();
        Locale locale = messages == null ? Locale.ROOT : messages.defaultLocale();
        String safeNs = sanitizeKeyPart(namespace);
        for (var spec : result.dialogs().values()) {
            QuickAction mode = spec.options().quickAction();
            if (mode == QuickAction.DISABLED) continue;
            var dialog = mode == QuickAction.BOOTSTRAP ? new CompiledDialog(spec, result.templates(), registry) : null;
            var key = DialogKeys.create(Key.key(safeNs, sanitizeKeyPath(spec.id())));
            var tag = spec.options().quickActionTag().equals("quick-actions")
                    ? DialogTagKeys.QUICK_ACTIONS : DialogTagKeys.PAUSE_SCREEN_ADDITIONS;
            lifecycle.registerEventHandler(RegistryEvents.DIALOG.compose(), event -> event.registry().register(key, builder -> {
                if (mode == QuickAction.LAUNCHER) {
                    var titleTemplate = spec.externalTitle() != null ? spec.externalTitle() : spec.title();
                    var title = titleTemplate.playerIndependent(messages)
                            ? titleTemplate.component(null, locale, messages, _ -> null, TagResolver.empty())
                            : Component.text(spec.id());
                    var labelTemplate = spec.options().launcherLabel();
                    var buttonLabel = labelTemplate != null && labelTemplate.playerIndependent(messages)
                            ? labelTemplate.component(null, locale, messages, _ -> null, TagResolver.empty())
                            : Component.translatable("gui.continue");
                    var action = ActionButton.builder(buttonLabel)
                            .action(DialogAction.customClick(launcherKey(safeNs, spec.id()), null)).build();
                    builder.base(DialogBase.builder(title).pause(false).build()).type(DialogType.notice(action));
                } else {
                    var actionContext = new DialogActionContext(null, null, dialog, null, DialogSubmission.EMPTY, Map.of());
                    var rendered = new PaperDialogRenderer(registry, snapshot, actionContext, locale, null)
                            .render(spec.options().defaultPage());
                    builder.base(rendered.base()).type(rendered.type());
                }
            }));
            lifecycle.registerEventHandler(LifecycleEvents.TAGS.postFlatten(RegistryKey.DIALOG),
                    event -> event.registrar().addToTag(tag, List.of(key)));
        }
    }

    static Key launcherKey(String namespace, String id) {
        return Key.key(sanitizeKeyPart(namespace), "aether_dialog/" + sanitizeKeyPath(id));
    }

    static String sanitizeKeyPart(String raw) {
        String lower = raw == null ? "aether" : raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
        return lower.isEmpty() ? "aether" : lower;
    }

    static String sanitizeKeyPath(String raw) {
        String lower = raw == null ? "dialog" : raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9/._-]", "_");
        return lower.isEmpty() ? "dialog" : lower;
    }

    private BootstrapDialogRegistrar() {}
}
