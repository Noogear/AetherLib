package com.aether.plugin;

import com.aether.command.AetherCommands;
import com.aether.command.annotation.Arg;
import com.aether.command.annotation.Command;
import com.aether.command.annotation.Perm;
import com.aether.command.annotation.Sub;
import com.aether.command.argument.SuggestionSource;
import com.aether.config.paper.MessageBundle;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.hook.skin.SkinService;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.packet.AetherNettyIngress;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.studio.StudioDevBridgeRegistry;
import com.aether.text.TagArgs;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.trigger.TriggerService;
import com.aether.trigger.debug.TriggerDebugger;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Administrative commands for {@code /aetherlib}, dogfooding {@link AetherCommands}
 * (zero manual Brigadier tree wiring).
 */
@Command(name = "aetherlib", permission = "aetherlib.admin", autoHelp = true)
@Perm("aetherlib.admin")
public final class AetherLibAdminCommands {

    private final AetherLibPlugin plugin;
    private final AetherServiceHub runtime;
    private final MessageBundle messages;
    private final DiagnosticsRegistry diagnosticsRegistry;
    private final AetherPlaceholders placeholders;
    private final SkinService skins;
    private final AsyncSpatialEngine spatial;
    private final TriggerService triggers;
    private final StudioDevBridge devBridge;
    private final StudioDevBridgeRegistry devBridgeRegistry;

    private AetherLibAdminCommands(
            AetherLibPlugin plugin,
            AetherServiceHub runtime,
            MessageBundle messages,
            DiagnosticsRegistry diagnosticsRegistry,
            AetherPlaceholders placeholders,
            SkinService skins,
            AsyncSpatialEngine spatial,
            TriggerService triggers,
            StudioDevBridge devBridge,
            StudioDevBridgeRegistry devBridgeRegistry
    ) {
        this.plugin = plugin;
        this.runtime = runtime;
        this.messages = messages;
        this.diagnosticsRegistry = diagnosticsRegistry;
        this.placeholders = placeholders;
        this.skins = skins;
        this.spatial = spatial;
        this.triggers = triggers;
        this.devBridge = devBridge;
        this.devBridgeRegistry = devBridgeRegistry;
    }

    static AetherCommands register(
            AetherLibPlugin plugin,
            AetherServiceHub runtime,
            MessageBundle messages,
            DiagnosticsRegistry diagnosticsRegistry,
            AetherPlaceholders placeholders,
            SkinService skins,
            AsyncSpatialEngine spatial,
            TriggerService triggers,
            StudioDevBridge devBridge,
            StudioDevBridgeRegistry devBridgeRegistry
    ) {
        AetherCommands commands = AetherCommands.create(plugin);
        commands.registerSuggester("aetherlib", "plugins",
                SuggestionSource.strings(_ -> diagnosticsRegistry.registeredPlugins()));
        commands.registerSuggester("aetherlib", "devbridge-actions",
                SuggestionSource.strings(_ -> List.of("status", "enable", "disable", "token", "rotate-token")));
        commands.registerSuggester("aetherlib", "debug-targets", SuggestionSource.strings(_ -> {
            List<String> targets = new ArrayList<>();
            targets.add("*");
            targets.add("off");
            for (Player online : plugin.getServer().getOnlinePlayers()) {
                targets.add(online.getName());
            }
            return targets;
        }));
        commands.registerSuggester("aetherlib", "triggers", SuggestionSource.strings(_ -> {
            List<String> ids = new ArrayList<>(triggers.bus().demands().size() + 1);
            ids.add("*");
            ids.addAll(triggers.bus().demands().keySet());
            return ids;
        }));
        commands.register("aetherlib", new AetherLibAdminCommands(
                plugin, runtime, messages, diagnosticsRegistry, placeholders, skins, spatial, triggers, devBridge, devBridgeRegistry));
        commands.attachToLifecycle();
        return commands;
    }

    @Sub(value = "status", desc = "Show AetherLib core status and plugin diagnostics")
    public void status(CommandSender sender, @Arg(value = "plugin", optional = true, suggest = "plugins") @Nullable String targetPlugin) {
        if (targetPlugin == null || targetPlugin.isBlank()) {
            sendCoreStatus(sender);
            sendDiagnostics(sender, null);
        } else {
            sendDiagnostics(sender, targetPlugin);
        }
    }

    @Sub(value = "triggers", desc = "List active trigger channel demands")
    public void triggers(CommandSender sender) {
        triggers.bus().demands().forEach((id, demand) -> messages.send(sender,
                "admin.trigger-entry", TagArgs.of("id", id, "demand", demand)));
    }

    @Sub(value = "trigger-debug", desc = "Watch or stop trigger debug stream")
    public void triggerDebug(
            CommandSender sender,
            @Arg(value = "target", suggest = "debug-targets") String target,
            @Arg(value = "trigger", optional = true, greedy = true, suggest = "triggers") @Nullable String rawFilter
    ) {
        if ("off".equalsIgnoreCase(target)) {
            UUID watcherId = sender instanceof Player player ? player.getUniqueId() : TriggerDebugger.CONSOLE;
            triggers.bus().debugger().unwatch(watcherId);
            messages.sendArgs(sender, "admin.trigger-debug-off");
            return;
        }
        String playerName = "*".equals(target) ? null : target;
        debugTrigger(sender, playerName, rawFilter == null ? "*" : rawFilter);
    }

    @Sub(value = "world", desc = "Show world backend diagnostics")
    public void world(CommandSender sender) {
        var diagnostics = new com.aether.world.backend.PaperDirectWorldOps(true, null).diagnostics();
        messages.send(sender, "admin.world-backend", TagArgs.of("backend", diagnostics.backendId()));
        diagnostics.capabilities().forEach((feature, status) ->
                messages.send(sender, "admin.world-capability", TagArgs.of("feature", feature, "status", status)));
    }

    @Sub(value = "engines", desc = "Show active shared runtime engines")
    public void engines(CommandSender sender) {
        messages.send(sender, "admin.status-engines", TagArgs.of("engines", runtime.activeEngines()));
        var loops = runtime.findEngine(ShardedEventLoopGroup.class);
        if (loops != null) {
            loops.shardStats().forEach(shard -> sender.sendMessage(shard.toString()));
        }
    }

    @Sub(value = "plugins", desc = "Show active modular Aether plugins")
    public void plugins(CommandSender sender) {
        messages.send(sender, "admin.status-plugins", TagArgs.of("plugins", runtime.activePlugins()));
    }

    @Sub(value = "placeholders", desc = "Show placeholder expansion statistics")
    public void placeholders(CommandSender sender) {
        var expansions = placeholders.hub().expansions();
        messages.send(sender, "admin.placeholders-header", TagArgs.of("count", expansions.size()));
        for (var expansion : expansions) {
            var stats = expansion.stats();
            long requests = stats.hits() + stats.misses();
            long hitPercent = requests == 0 ? 0 : Math.round(100.0 * stats.hits() / requests);
            messages.send(sender, "admin.placeholders-entry", TagArgs.of(
                    "id", stats.identifier(),
                    "exact", stats.exact(),
                    "patterns", stats.patterns(),
                    "papi", placeholders.isExported(stats.identifier()),
                    "hit", hitPercent,
                    "epochs", stats.epochBuckets()));
        }
    }

    @Sub(value = "diagnostics", desc = "Collect registered plugin diagnostics")
    public void diagnostics(CommandSender sender, @Arg(value = "plugin", optional = true, suggest = "plugins") @Nullable String pluginName) {
        sendDiagnostics(sender, (pluginName == null || pluginName.isBlank()) ? null : pluginName);
    }

    @Sub(value = "gc-caches", desc = "Flush shared skin, placeholder, and protection caches")
    public void gcCaches(CommandSender sender) {
        skins.clearCache();
        CompiledPlaceholderTemplate.clearTemplateCache();
        placeholders.hub().clearCaches();
        com.aether.protection.ProtectionService.clearSharedCache(runtime);
        messages.send(sender, "admin.gc-caches-done");
    }

    @Sub(value = "devbridge", desc = "Manage localhost StudioDevBridge for AetherStudio live preview & reload")
    public void devBridge(
            CommandSender sender,
            @Arg(value = "action", optional = true, suggest = "devbridge-actions") @Nullable String action
    ) {
        String op = (action == null || action.isBlank()) ? "status" : action.trim().toLowerCase(java.util.Locale.ROOT);
        switch (op) {
            case "enable", "start" -> {
                try {
                    devBridge.start();
                    plugin.getConfig().set("dev-bridge.enabled", true);
                    plugin.getConfig().set("dev-bridge.token", devBridge.token());
                    plugin.saveConfig();
                    messages.send(sender, "admin.devbridge-started", TagArgs.of(
                            "port", devBridge.boundPort(),
                            "token", devBridge.token()));
                } catch (Exception ex) {
                    messages.send(sender, "admin.devbridge-error", TagArgs.of("error", ex.getMessage()));
                }
            }
            case "disable", "stop" -> {
                devBridge.stop();
                plugin.getConfig().set("dev-bridge.enabled", false);
                plugin.saveConfig();
                messages.send(sender, "admin.devbridge-stopped");
            }
            case "token" -> messages.send(sender, "admin.devbridge-token", TagArgs.of(
                    "port", devBridge.boundPort(),
                    "token", devBridge.token()));
            case "rotate-token", "rotate" -> {
                String next = devBridge.rotateToken();
                plugin.getConfig().set("dev-bridge.token", next);
                plugin.saveConfig();
                messages.send(sender, "admin.devbridge-token", TagArgs.of(
                        "port", devBridge.boundPort(),
                        "token", next));
            }
            default -> messages.send(sender, "admin.devbridge-status", TagArgs.of(
                    "state", devBridge.isRunning() ? "RUNNING" : "STOPPED",
                    "port", devBridge.boundPort(),
                    "plugins", devBridgeRegistry.pluginNames()));
        }
    }

    private void sendCoreStatus(CommandSender sender) {
        messages.send(sender, "admin.status-abi", TagArgs.of("abi", runtime.abiVersion()));
        messages.send(sender, "admin.status-plugins", TagArgs.of("plugins", runtime.activePlugins()));
        messages.send(sender, "admin.status-engines", TagArgs.of("engines", runtime.activeEngines()));
        messages.send(sender, "admin.status-spatial", TagArgs.of(
                "pump", spatial.pumpMode(),
                "tasks", spatial.playerTaskCount(),
                "channels", spatial.highFreqCount(),
                "subs", spatial.subscriptionCount()));
        if (plugin.getServer().getPluginManager().isPluginEnabled("packetevents")) {
            var router = runtime.findEngine(AetherNettyIngress.class);
            messages.send(sender, "admin.status-packet-router", TagArgs.of(
                    "listeners", router == null ? 0 : router.listenerCount(),
                    "routes", router == null ? 0 : router.routeCount(),
                    "skip_rate", router == null ? 0 : router.skipRate()));
        }
    }

    private void sendDiagnostics(CommandSender sender, @Nullable String pluginName) {
        var snapshots = pluginName == null ? diagnosticsRegistry.collectAll() : diagnosticsRegistry.collectForPlugin(pluginName);
        if (snapshots.isEmpty()) {
            sender.sendMessage(Component.text(pluginName == null
                    ? "No Aether plugin diagnostics registered."
                    : "No diagnostics for plugin: " + pluginName));
            return;
        }
        for (var snap : snapshots) {
            sender.sendMessage(Component.text("[" + snap.plugin() + "/" + snap.section() + "] " + snap.metrics()));
        }
    }

    private void debugTrigger(CommandSender sender, @Nullable String playerName, String rawFilter) {
        String filter = rawFilter == null || rawFilter.isBlank() ? "*" : rawFilter.trim();
        UUID targetPlayerId = null;
        String displayTarget = "*";
        if (playerName != null && !playerName.equals("*")) {
            Player target = plugin.getServer().getPlayerExact(playerName);
            if (target == null) {
                messages.sendArgs(sender, "admin.trigger-debug-invalid");
                return;
            }
            targetPlayerId = target.getUniqueId();
            displayTarget = target.getName();
        }
        if (!filter.equals("*") && !triggers.bus().isRegistered(filter)) {
            messages.sendArgs(sender, "admin.trigger-debug-invalid");
            return;
        }
        UUID watcherId = sender instanceof Player player ? player.getUniqueId() : TriggerDebugger.CONSOLE;
        Consumer<String> lineSink;
        if (sender instanceof Player) {
            lineSink = line -> {
                Player live = plugin.getServer().getPlayer(watcherId);
                if (live != null && live.isOnline()) {
                    live.getScheduler().run(plugin, _ -> live.sendMessage(Component.text(line)), null);
                } else {
                    triggers.bus().debugger().unwatch(watcherId);
                }
            };
        } else {
            lineSink = line -> plugin.getSLF4JLogger().info("{}", line);
        }
        triggers.bus().debugger().watch(watcherId, targetPlayerId, filter, lineSink);
        messages.sendArgs(sender, "admin.trigger-debug-on", "player", displayTarget, "trigger", filter);
    }
}
