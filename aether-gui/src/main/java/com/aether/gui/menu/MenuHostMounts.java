package com.aether.gui.menu;

import com.aether.action.ActionResult;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.ResourceProvider;
import com.aether.config.paper.MessageBundle;
import com.aether.dialog.DeclarativeDialogHost;
import com.aether.dialog.DialogModule;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Helper managing mounted addon menu directories and the built-in confirmation dialog
 * for {@link DeclarativeMenuHost}.
 */
final class MenuHostMounts {

    record MountedSource(
            String sourceId,
            MenuDirectoryLoader loader,
            Set<String> loadedMenuIds,
            @Nullable AutoCloseable messageNamespaceHandle
    ) {}

    private final Map<String, MountedSource> mountedSources = new ConcurrentHashMap<>();

    boolean isEmpty() {
        return mountedSources.isEmpty();
    }

    DeclarativeDialogHost mountConfirmDialog(
            Plugin owner,
            MenuRegistry registry,
            Path directory,
            ResourceProvider resources,
            MessageBundle messages
    ) {
        Path file = directory.resolve("confirm.yml");
        if (!Files.exists(file)) {
            try (var source = resources.open("dialogs/confirm.yml")) {
                if (source == null) throw new IllegalArgumentException("Missing bundled dialogs/confirm.yml");
                Files.createDirectories(directory);
                Files.copy(source, file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        var dialogs = DialogModule.host(owner, directory, messages);
        dialogs.registry().requireDialog("confirm");
        dialogs.registry().registerActionHandle("menu:confirm", context -> {
            if (!(context.value("confirm") instanceof Runnable action)) {
                String key = (messages != null && messages.hasKey(context.locale(), "aether.gui.confirm_expired"))
                        ? "aether.gui.confirm_expired" : "<lang:commands.failed>";
                return ActionResult.fail("NO_CONFIRMATION", key);
            }
            context.back();
            action.run();
            return ActionResult.CONTINUE;
        });
        dialogs.registry().registerActionHandle("menu:sound", context -> {
            String argument = context.variable("row.argument");
            if (argument != null && !argument.isBlank()) {
                GuiReactionCompiler.executeAction(
                        GuiReactionCompiler.compileAction("sound: " + argument, registry),
                        null, context.player(), MenuSession.EMPTY, registry);
            }
            return ActionResult.CONTINUE;
        });
        var diagnostics = dialogs.reload();
        if (diagnostics.hasErrors()) {
            dialogs.close();
            throw new IllegalArgumentException(diagnostics.formatAll());
        }
        return dialogs;
    }

    AutoCloseable mountMenuSource(
            MenuRegistry registry,
            String sourceId,
            Path addonMenusDir,
            ConfigManager configManager,
            @Nullable ResourceProvider resourceProvider,
            Collection<String> defaultMenuResources,
            @Nullable MessageBundle addonMessages
    ) {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(addonMenusDir, "addonMenusDir");
        Objects.requireNonNull(configManager, "configManager");
        String normId = sourceId.trim().toLowerCase(Locale.ROOT);
        AutoCloseable msgHandle = null;
        MessageBundle hostMessages = registry.messages();
        if (hostMessages != null && addonMessages != null) {
            msgHandle = hostMessages.mountNamespace(normId, addonMessages);
        }
        MenuDirectoryLoader extraLoader = new MenuDirectoryLoader(
                addonMenusDir,
                configManager,
                registry,
                resourceProvider != null ? resourceProvider : name -> null,
                defaultMenuResources
        );
        Set<String> ownedMenus = ConcurrentHashMap.newKeySet();
        var previous = registry.menusSnapshot();
        try {
            MenuDirectoryLoader.LoadReport report = extraLoader.loadAll(false);
            validate(registry, report.errors());
            ownedMenus.addAll(report.menuIds());
        } catch (RuntimeException failure) {
            restore(registry, previous);
            closeNamespace(msgHandle);
            throw failure;
        }
        MountedSource mounted = new MountedSource(normId, extraLoader, ownedMenus, msgHandle);
        mountedSources.put(normId, mounted);
        return () -> {
            if (mountedSources.remove(normId, mounted)) {
                for (String menuId : mounted.loadedMenuIds()) {
                    registry.unregisterMenu(menuId);
                }
                closeNamespace(mounted.messageNamespaceHandle());
            }
        };
    }

    MenuDirectoryLoader.LoadReport reloadAll(MenuRegistry registry, @Nullable MenuDirectoryLoader primaryLoader) {
        var previous = registry.menusSnapshot();
        List<String> allLoaded = new ArrayList<>();
        List<String> allErrors = new ArrayList<>();
        var sourceReports = new LinkedHashMap<MountedSource, MenuDirectoryLoader.LoadReport>();
        try {
            if (primaryLoader != null) {
                MenuDirectoryLoader.LoadReport report = primaryLoader.loadAll(true);
                allLoaded.addAll(report.menuIds());
                allErrors.addAll(report.errors());
            } else {
                registry.clearMenus();
            }
            for (MountedSource source : mountedSources.values()) {
                var report = source.loader().loadAll(false);
                sourceReports.put(source, report);
                allLoaded.addAll(report.menuIds());
                allErrors.addAll(report.errors());
            }
            validate(registry, allErrors);
            sourceReports.forEach((source, report) -> {
                source.loadedMenuIds().clear();
                source.loadedMenuIds().addAll(report.menuIds());
            });
            return new MenuDirectoryLoader.LoadReport(allLoaded.size(), allLoaded, List.of());
        } catch (RuntimeException failure) {
            restore(registry, previous);
            throw failure;
        }
    }

    static void validate(MenuRegistry registry, List<String> errors) {
        List<String> issues = new ArrayList<>(errors);
        issues.addAll(registry.validateMenus());
        if (!issues.isEmpty()) {
            throw new IllegalArgumentException("Invalid menus:\n" + String.join("\n", issues));
        }
    }

    static void restore(MenuRegistry registry, Map<String, CompiledMenu> previous) {
        registry.clearMenus();
        previous.forEach(registry::restoreMenu);
    }

    private static void closeNamespace(@Nullable AutoCloseable handle) {
        if (handle == null) return;
        try {
            handle.close();
        } catch (Exception ignored) {
        }
    }
}
