package com.aether.plugin;

import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.yaml.YamlFormat;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.hook.skin.SkinService;
import com.aether.item.CustomContentReloadBridge;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.packet.AetherNettyIngress;
import com.aether.packet.ChunkSpatialVisibilityIndex;
import com.aether.packet.VisibilityMode;
import com.aether.packet.advancement.LKeyProjectionHub;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.text.AetherText;
import com.aether.text.TagArgs;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.trigger.TriggerService;
import com.aether.trigger.debug.TriggerDebugger;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public final class AetherLibPlugin extends JavaPlugin implements Listener {
    private AetherServiceHub runtime;
    private TriggerService triggers;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        var configManager = ConfigManager.builder().format(YamlFormat.create()).build();
        var messages = MessageBundle.loadDefault(configManager, getDataPath(), this::getResource,
                getConfig().getString("locale", "zh_CN"), "lang/zh_CN.yml", "lang/en_US.yml");
        getServer().getPluginManager().registerEvents(new com.aether.runtime.hub.AetherServices(), this);
        runtime = AetherServiceHub.install(this);
        var diagnosticsRegistry = com.aether.runtime.diagnostics.DiagnosticsRegistry.sharedOrLocal(this);
        com.aether.runtime.PlayerIdentityCache.sharedOrLocal(this);
        com.aether.packet.hud.HudArbitrator.sharedOrLocal(this);
        AetherText.setPlugin(this);
        var placeholders = AetherPlaceholders.runtime(this);
        LoadedChunkRegistry.sharedOrLocal(this);
        CustomContentReloadBridge.attach(this);
        var skins = SkinService.sharedOrLocal(this);
        AetherNettyIngress.installBootstrap(this);
        var spatial = AsyncSpatialEngine.sharedOrLocal(this);
        triggers = TriggerService.sharedOrLocal(this);
        LKeyProjectionHub.sharedOrLocal(this);
        getServer().getPluginManager().registerEvents(this, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> event.registrar().register(
                Commands.literal("aetherlib")
                        .requires(source -> source.getSender().hasPermission("aetherlib.admin"))
                        .then(Commands.literal("status")
                                .executes(context -> {
                                    var sender = context.getSource().getSender();
                                    messages.send(sender, "admin.status-abi", TagArgs.of("abi", runtime.abiVersion()));
                                    messages.send(sender, "admin.status-plugins", TagArgs.of("plugins", runtime.activePlugins()));
                                    messages.send(sender, "admin.status-engines", TagArgs.of("engines", runtime.activeEngines()));
                                    messages.send(sender, "admin.status-spatial", TagArgs.of(
                                            "pump", spatial.pumpMode(),
                                            "tasks", spatial.playerTaskCount(),
                                            "channels", spatial.highFreqCount(),
                                            "subs", spatial.subscriptionCount()));
                                    if (getServer().getPluginManager().isPluginEnabled("packetevents")) {
                                        messages.send(sender, "admin.status-packet-nodes", TagArgs.of(
                                                "chunk_only", ChunkSpatialVisibilityIndex.nodeCount(VisibilityMode.CHUNK_ONLY),
                                                "near_radius", ChunkSpatialVisibilityIndex.nodeCount(VisibilityMode.NEAR_RADIUS)));
                                        var router = runtime.findEngine(AetherNettyIngress.class);
                                        messages.send(sender, "admin.status-packet-router", TagArgs.of(
                                                "listeners", router == null ? 0 : router.listenerCount(),
                                                "routes", router == null ? 0 : router.routeCount(),
                                                "skip_rate", router == null ? 0 : router.skipRate()));
                                    }
                                    return 1;
                                }))
                        .then(Commands.literal("triggers").executes(context -> {
                            var sender = context.getSource().getSender();
                            triggers.bus().demands().forEach((id, demand) -> messages.send(sender,
                                    "admin.trigger-entry", TagArgs.of("id", id, "demand", demand)));
                            return 1;
                        }))
                        .then(Commands.literal("trigger-debug")
                                .then(Commands.literal("off").executes(context -> {
                                    var sender = context.getSource().getSender();
                                    UUID watcherId = sender instanceof Player player
                                            ? player.getUniqueId() : TriggerDebugger.CONSOLE;
                                    triggers.bus().debugger().unwatch(watcherId);
                                    messages.sendArgs(sender, "admin.trigger-debug-off");
                                    return 1;
                                }))
                                .then(Commands.literal("*")
                                        .executes(context -> debugTrigger(context, triggers, messages, null, "*"))
                                        .then(Commands.argument("trigger", StringArgumentType.greedyString())
                                                .suggests((_, builder) -> suggestTriggers(triggers, builder))
                                                .executes(context -> debugTrigger(context, triggers, messages, null,
                                                        StringArgumentType.getString(context, "trigger")))))
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests((_, builder) -> suggestPlayers(builder))
                                        .executes(context -> debugTrigger(context, triggers, messages,
                                                StringArgumentType.getString(context, "player"), "*"))
                                        .then(Commands.argument("trigger", StringArgumentType.greedyString())
                                                .suggests((_, builder) -> suggestTriggers(triggers, builder))
                                                .executes(context -> debugTrigger(context, triggers, messages,
                                                        StringArgumentType.getString(context, "player"),
                                                        StringArgumentType.getString(context, "trigger"))))))
                        .then(Commands.literal("world").executes(context -> {
                            var diagnostics = new com.aether.world.backend.PaperDirectWorldOps(true, null).diagnostics();
                            var sender = context.getSource().getSender();
                            messages.send(sender, "admin.world-backend", TagArgs.of("backend", diagnostics.backendId()));
                            diagnostics.capabilities().forEach((feature, status) ->
                                    messages.send(sender, "admin.world-capability", TagArgs.of("feature", feature, "status", status)));
                            return 1;
                        }))
                        .then(Commands.literal("engines").executes(context -> {
                            var sender = context.getSource().getSender();
                            messages.send(sender, "admin.status-engines", TagArgs.of("engines", runtime.activeEngines()));
                            var loops = runtime.findEngine(ShardedEventLoopGroup.class);
                            if (loops != null) {
                                loops.shardStats().forEach(shard -> sender.sendMessage(shard.toString()));
                            }
                            return 1;
                        }))
                        .then(Commands.literal("plugins").executes(context -> {
                            messages.send(context.getSource().getSender(), "admin.status-plugins",
                                    TagArgs.of("plugins", runtime.activePlugins()));
                            return 1;
                        }))
                        .then(Commands.literal("placeholders").executes(context -> {
                            var sender = context.getSource().getSender();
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
                            return 1;
                        }))
                        .then(Commands.literal("diagnostics")
                                .executes(context -> {
                                    var sender = context.getSource().getSender();
                                    var snapshots = diagnosticsRegistry.collectAll();
                                    if (snapshots.isEmpty()) {
                                        sender.sendMessage(Component.text("No Aether plugin diagnostics registered."));
                                    } else {
                                        for (var snap : snapshots) {
                                            sender.sendMessage(Component.text("[" + snap.plugin() + "/" + snap.section() + "] " + snap.metrics()));
                                        }
                                    }
                                    return 1;
                                })
                                .then(Commands.argument("plugin", StringArgumentType.word())
                                        .executes(context -> {
                                            var sender = context.getSource().getSender();
                                            String target = StringArgumentType.getString(context, "plugin");
                                            var snapshots = diagnosticsRegistry.collectForPlugin(target);
                                            if (snapshots.isEmpty()) {
                                                sender.sendMessage(Component.text("No diagnostics for plugin: " + target));
                                            } else {
                                                for (var snap : snapshots) {
                                                    sender.sendMessage(Component.text("[" + snap.plugin() + "/" + snap.section() + "] " + snap.metrics()));
                                                }
                                            }
                                            return 1;
                                        })))
                        .then(Commands.literal("gc-caches").executes(context -> {
                            skins.clearCache();
                            CompiledPlaceholderTemplate.clearTemplateCache();
                            placeholders.hub().clearCaches();
                            com.aether.protection.ProtectionService.clearSharedCache(runtime);
                            messages.send(context.getSource().getSender(), "admin.gc-caches-done");
                            return 1;
                        })).build()));
    }

    private CompletableFuture<Suggestions> suggestPlayers(SuggestionsBuilder builder) {
        String rem = builder.getRemainingLowerCase();
        if ("*".startsWith(rem)) builder.suggest("*");
        if ("off".startsWith(rem)) builder.suggest("off");
        for (Player online : getServer().getOnlinePlayers()) {
            if (online.getName().toLowerCase(Locale.ROOT).startsWith(rem)) {
                builder.suggest(online.getName());
            }
        }
        return builder.buildFuture();
    }

    private static CompletableFuture<Suggestions> suggestTriggers(TriggerService triggers, SuggestionsBuilder builder) {
        String rem = builder.getRemainingLowerCase();
        if ("*".startsWith(rem)) builder.suggest("*");
        for (String id : triggers.bus().demands().keySet()) {
            if (id.toLowerCase(Locale.ROOT).startsWith(rem)) {
                builder.suggest(id);
            }
        }
        return builder.buildFuture();
    }

    private int debugTrigger(CommandContext<CommandSourceStack> context, TriggerService triggers,
                             MessageBundle messages, @Nullable String playerName, String rawFilter) {
        String filter = rawFilter == null || rawFilter.isBlank() ? "*" : rawFilter.trim();
        var sender = context.getSource().getSender();
        UUID targetPlayerId = null;
        String displayTarget = "*";
        if (playerName != null && !playerName.equals("*")) {
            Player target = getServer().getPlayerExact(playerName);
            if (target == null) {
                messages.sendArgs(sender, "admin.trigger-debug-invalid");
                return 0;
            }
            targetPlayerId = target.getUniqueId();
            displayTarget = target.getName();
        }
        if (!filter.equals("*") && !triggers.bus().isRegistered(filter)) {
            messages.sendArgs(sender, "admin.trigger-debug-invalid");
            return 0;
        }
        UUID watcherId = sender instanceof Player player ? player.getUniqueId() : TriggerDebugger.CONSOLE;
        Consumer<String> lineSink;
        if (sender instanceof Player) {
            lineSink = line -> {
                Player live = getServer().getPlayer(watcherId);
                if (live != null && live.isOnline()) {
                    live.getScheduler().run(this, _ -> live.sendMessage(Component.text(line)), null);
                } else {
                    triggers.bus().debugger().unwatch(watcherId);
                }
            };
        } else {
            lineSink = line -> getSLF4JLogger().info("{}", line);
        }
        triggers.bus().debugger().watch(watcherId, targetPlayerId, filter, lineSink);
        messages.sendArgs(sender, "admin.trigger-debug-on", "player", displayTarget, "trigger", filter);
        return 1;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (triggers != null) {
            triggers.bus().debugger().unwatch(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin() != this) {
            AetherServiceHub.closePluginScope(event.getPlugin());
        }
    }

    @Override
    public void onDisable() {
        AetherText.setPlugin(null);
        triggers = null;
        if (runtime != null) {
            runtime.close();
            runtime = null;
        }
        AetherText.setExternalPlaceholderBackend(null);
        getServer().getServicesManager().unregisterAll(this);
    }
}
