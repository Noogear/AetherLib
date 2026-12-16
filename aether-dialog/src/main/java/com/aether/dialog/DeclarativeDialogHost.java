package com.aether.dialog;

import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.MessageBundle;
import com.aether.dialog.ast.DialogSpec.QuickAction;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

public final class DeclarativeDialogHost implements AutoCloseable {
    private final DialogRegistry registry;
    private final DialogSessionManager sessions;
    private final DialogClickRouter clicks;
    private final Path directory;
    private final String namespace;
    private final AutoCloseable screen;
    private final Map<String, AutoCloseable> launchers = new HashMap<>();
    private boolean closed;

    public DeclarativeDialogHost(Plugin plugin, Path directory, MessageBundle messages) {
        this(plugin, directory, messages, DialogPresentationPolicy.detect(plugin, _ -> true),
                plugin.getName().toLowerCase(Locale.ROOT));
    }

    public DeclarativeDialogHost(Plugin plugin, Path directory, MessageBundle messages,
                                 DialogPresentationPolicy policy, String namespace) {
        this.directory = directory;
        this.namespace = namespace;
        registry = new DialogRegistry(messages, com.aether.action.ActionRegistry.sharedOrLocal(plugin));
        sessions = new DialogSessionManager(plugin, registry, policy);
        clicks = new DialogClickRouter(plugin);
        screen = ScreenOpener.Registry.forPlugin(plugin).register(plugin, "dialog", sessions::open,
                id -> registry.compiled(id) != null);
    }

    public synchronized ConfigDiagnostics reload() {
        if (closed) throw new IllegalStateException("Dialog host is closed");
        var result = registry.reload(directory);
        if (!result.hasErrors()) {
            var activeDialogs = registry.snapshot().dialogs();
            var it = launchers.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                var current = activeDialogs.get(entry.getKey());
                if (current == null || current.spec().options().quickAction() != QuickAction.LAUNCHER) {
                    try {
                        entry.getValue().close();
                    } catch (Exception ignored) {
                    }
                    it.remove();
                }
            }
            activeDialogs.forEach((id, dialog) -> {
                if (dialog.spec().options().quickAction() == QuickAction.LAUNCHER) {
                    launchers.computeIfAbsent(id, name -> clicks.register(BootstrapDialogRegistrar.launcherKey(namespace, name),
                            (player, _) -> {
                                var current = registry.compiled(name);
                                if (current != null && current.spec().options().quickAction() == QuickAction.LAUNCHER) {
                                    open(player, name, Map.of());
                                }
                            }));
                }
            });
        }
        return result;
    }

    public CompletableFuture<ConfigDiagnostics> reloadAsync() {
        return CompletableFuture.supplyAsync(this::reload);
    }

    public DialogRegistry registry() { return registry; }
    public DialogClickRouter clicks() { return clicks; }

    public boolean open(Player player, String id, Map<String, ?> variables) {
        return sessions.open(player, id, variables, null);
    }

    public boolean open(Player player, String id, DialogSession session) {
        return sessions.open(player, id, session.variables(), session.back(), session.liveVars());
    }

    public void redraw(Player player) { sessions.redraw(player); }
    public void close(Player player) { sessions.close(player); }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        sessions.close();
        clicks.close();
        launchers.clear();
        try {
            screen.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
