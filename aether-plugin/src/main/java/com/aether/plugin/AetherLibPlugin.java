package com.aether.plugin;

import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.yaml.YamlFormat;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.text.TagArgs;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.hook.skin.SkinService;
import com.aether.item.CustomContentReloadBridge;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.packet.ChunkSpatialVisibilityIndex;
import com.aether.packet.VisibilityMode;
import com.aether.packet.AetherNettyIngress;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.text.AetherText;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class AetherLibPlugin extends JavaPlugin implements Listener {
    private AetherServiceHub runtime;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        var configManager = ConfigManager.builder().format(YamlFormat.create()).build();
        var messages = MessageBundle.loadDefault(configManager, getDataPath(), this::getResource,
                getConfig().getString("locale", "zh_CN"), "lang/zh_CN.yml", "lang/en_US.yml");
        runtime = AetherServiceHub.install(this);
        AetherText.setPlugin(this);
        var placeholders = AetherPlaceholders.runtime(this);
        LoadedChunkRegistry.sharedOrLocal(this);
        CustomContentReloadBridge.attach(this);
        var skins = SkinService.sharedOrLocal(this);
        AetherNettyIngress.installBootstrap(this);
        var spatial = AsyncSpatialEngine.sharedOrLocal(this);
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
                        .then(Commands.literal("gc-caches").executes(context -> {
                            skins.clearCache();
                            CompiledPlaceholderTemplate.clearTemplateCache();
                            placeholders.hub().clearCaches();
                            com.aether.protection.ProtectionService.clearSharedCache(runtime);
                            messages.send(context.getSource().getSender(), "admin.gc-caches-done");
                            return 1;
                        })).build()));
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
        if (runtime != null) {
            runtime.close();
            runtime = null;
        }
        AetherText.setExternalPlaceholderBackend(null);
        getServer().getServicesManager().unregisterAll(this);
    }
}
